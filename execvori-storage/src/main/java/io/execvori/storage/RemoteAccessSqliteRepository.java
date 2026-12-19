package io.execvori.storage;

import static io.execvori.control.access.RemoteAccessProtocol.*;

import io.execvori.control.access.RemoteAccessService;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.control.store.StoreNotFoundException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Uses only the owning SqliteExecutionStore's synchronized JDBC connection. */
final class RemoteAccessSqliteRepository {
    private static final DateTimeFormatter TIME = new DateTimeFormatterBuilder().appendInstant(9).toFormatter();
    private final Connection db;
    private final TeamSqliteRepository teams;

    RemoteAccessSqliteRepository(Connection db, TeamSqliteRepository teams) { this.db = db; this.teams = teams; }

    void createInvitation(InvitationView invitation, String tokenHash) {
        validateInvitation(invitation, tokenHash);
        tx(() -> {
            teams.requireLegacyInvitation(invitation);
            insertInvitation(invitation, tokenHash);
            return null;
        });
    }

    void createTeamInvitation(UUID memberId, InvitationView invitation, String tokenHash, Instant now) {
        validateInvitation(invitation, tokenHash);
        tx(() -> {
            teams.requireTeamInvitation(memberId, invitation);
            insertInvitation(invitation, tokenHash);
            teams.linkInvitation(memberId, invitation, now);
            return null;
        });
    }

    private static void validateInvitation(InvitationView invitation, String tokenHash) {
        hash(tokenHash);
        if (invitation.projectIds().isEmpty() || invitation.projectIds().size() > 100
                || invitation.consumedAt() != null || invitation.revokedAt() != null || invitation.deviceId() != null) {
            throw new IllegalArgumentException("A new invitation requires an explicit project scope and unused identity");
        }
    }

    private void insertInvitation(InvitationView invitation, String tokenHash) throws SQLException {
        update("INSERT INTO access_invitations(id,name,role,token_hash,created_at,expires_at,session_seconds,allow_task_creation) VALUES(?,?,?,?,?,?,?,?)",
                    invitation.id(), invitation.name(), invitation.role(), tokenHash, invitation.createdAt(),
                    invitation.expiresAt(), invitation.sessionSeconds(), invitation.allowTaskCreation() ? 1 : 0);
            int ordinal = 0;
            for (UUID project : invitation.projectIds()) {
                update("INSERT INTO access_invitation_projects(invitation_id,project_id,ordinal) VALUES(?,?,?)",
                        invitation.id(), project, ordinal++);
            }
            completeAudit(null, AuditAction.INVITATION_CREATED, invitation.id(), invitation.createdAt());
    }

    List<InvitationView> invitations(int limit, long offset) {
        page(limit, offset);
        return read(() -> rows("SELECT * FROM access_invitations ORDER BY rowid DESC LIMIT ? OFFSET ?",
                this::invitation, limit, offset));
    }

    InvitationView revokeInvitation(UUID id, Instant now) {
        return tx(() -> {
            InvitationView old = requiredInvitation(id);
            if (old.revokedAt() == null) {
                update("UPDATE access_invitations SET revoked_at=? WHERE id=?", now, id);
                completeAudit(null, AuditAction.INVITATION_REVOKED, id, now);
            }
            return requiredInvitation(id);
        });
    }

    Device pair(String tokenHash, UUID deviceId, String credentialHash, Instant now) {
        hash(tokenHash); hash(credentialHash); Objects.requireNonNull(deviceId);
        return tx(() -> {
            InvitationView invitation = one("SELECT * FROM access_invitations WHERE token_hash=?", this::invitation, tokenHash)
                    .orElseThrow(RemoteAccessService::pairingUnavailable);
            if (invitation.consumedAt() != null || invitation.revokedAt() != null
                    || !invitation.expiresAt().isAfter(now) || now.isBefore(invitation.createdAt())) {
                throw RemoteAccessService.pairingUnavailable();
            }
            if (invitation.projectIds().isEmpty()) throw new StoreConflictException("Invitation scope is unavailable");
            teams.requirePairing(invitation);
            update("INSERT INTO access_devices(id,invitation_id,name,role,credential_hash,created_at,expires_at,last_seen_at,allow_task_creation) VALUES(?,?,?,?,?,?,?,?,?)",
                    deviceId, invitation.id(), invitation.name(), invitation.role(), credentialHash,
                    now, now.plusSeconds(invitation.sessionSeconds()), now, invitation.allowTaskCreation() ? 1 : 0);
            update("INSERT INTO access_device_projects(device_id,project_id,ordinal) SELECT ?,project_id,ordinal "
                    + "FROM access_invitation_projects WHERE invitation_id=?", deviceId, invitation.id());
            int consumed = update("UPDATE access_invitations SET consumed_at=?,device_id=? "
                    + "WHERE id=? AND consumed_at IS NULL AND revoked_at IS NULL", now, deviceId, invitation.id());
            if (consumed != 1) throw RemoteAccessService.pairingUnavailable();
            completeAudit(deviceId, AuditAction.PAIRED, invitation.id(), now);
            return requiredDevice(deviceId);
        });
    }

    Optional<Device> authenticate(String credentialHash, Instant now) {
        hash(credentialHash);
        return read(() -> {
            Optional<Device> found = one("SELECT * FROM access_devices WHERE credential_hash=?", this::device, credentialHash);
            if (found.isEmpty()) return Optional.empty();
            Device device = found.get();
            if (device.revokedAt() != null || !device.expiresAt().isAfter(now) || now.isBefore(device.createdAt())) {
                return Optional.empty();
            }
            if (teams.effectiveDevice(device, now).isEmpty()) return Optional.empty();
            // Authentication is checked on every request; presence writes are deliberately throttled.
            if (!device.lastSeenAt().plusSeconds(60).isAfter(now)) {
                update("UPDATE access_devices SET last_seen_at=? WHERE id=? AND revoked_at IS NULL", now, device.id());
                device = requiredDevice(device.id());
            }
            return teams.effectiveDevice(device, now);
        });
    }

    List<Device> devices(int limit, long offset) {
        page(limit, offset);
        return read(() -> rows("SELECT * FROM access_devices ORDER BY rowid DESC LIMIT ? OFFSET ?", this::device, limit, offset));
    }

    Device revokeDevice(UUID id, UUID actor, AuditAction action, Instant now) {
        if (action != AuditAction.DEVICE_REVOKED && action != AuditAction.LOGOUT) {
            throw new IllegalArgumentException("Invalid device revocation action");
        }
        if ((action == AuditAction.LOGOUT && !Objects.equals(id, actor))
                || (action == AuditAction.DEVICE_REVOKED && actor != null)) {
            throw new IllegalArgumentException("Device revocation actor does not match its authority");
        }
        return tx(() -> {
            Device old = requiredDevice(id);
            if (old.revokedAt() == null) {
                update("UPDATE access_devices SET revoked_at=? WHERE id=?", now, id);
                completeAudit(actor, action, id, now);
            }
            return requiredDevice(id);
        });
    }

    AuditEntry beginAudit(UUID id, UUID deviceId, AuditAction action, UUID resourceId, Instant now) {
        if (action != AuditAction.APPROVAL_ALLOW && action != AuditAction.APPROVAL_DENY
                && action != AuditAction.RUN_CANCEL && action != AuditAction.RUN_START
                && action != AuditAction.RUN_FOLLOW_UP && action != AuditAction.ACCESS_DENIED) {
            throw new IllegalArgumentException("The operation does not support a separate audit outcome");
        }
        Objects.requireNonNull(deviceId);
        return tx(() -> {
            update("INSERT INTO access_audit(id,device_id,action,resource_id,outcome,created_at) VALUES(?,?,?,?,'REQUESTED',?)",
                    id, deviceId, action, resourceId, now);
            return one("SELECT * FROM access_audit WHERE id=?", this::audit, id).orElseThrow();
        });
    }

    void finishAudit(UUID id, AuditOutcome outcome, Instant now) {
        if (outcome == null || outcome == AuditOutcome.REQUESTED) throw new IllegalArgumentException("A completed audit requires an outcome");
        tx(() -> {
            int changed = update("UPDATE access_audit SET outcome=?,completed_at=? WHERE id=? AND outcome='REQUESTED'",
                    outcome, now, id);
            if (changed != 1) throw new StoreConflictException("The requested audit outcome is unavailable");
            return null;
        });
    }

    List<AuditEntry> audits(int limit, long offset) {
        page(limit, offset);
        return read(() -> rows("SELECT * FROM access_audit ORDER BY sequence DESC LIMIT ? OFFSET ?", this::audit, limit, offset));
    }

    private void completeAudit(UUID actor, AuditAction action, UUID resourceId, Instant now) throws SQLException {
        update("INSERT INTO access_audit(id,device_id,action,resource_id,outcome,created_at,completed_at) VALUES(?,?,?,?,'SUCCEEDED',?,?)",
                UUID.randomUUID(), actor, action, resourceId, now, now);
    }

    private Device requiredDevice(UUID id) throws SQLException {
        return one("SELECT * FROM access_devices WHERE id=?", this::device, id)
                .orElseThrow(() -> new StoreNotFoundException("Remote device not found"));
    }

    private InvitationView requiredInvitation(UUID id) throws SQLException {
        return one("SELECT * FROM access_invitations WHERE id=?", this::invitation, id)
                .orElseThrow(() -> new StoreNotFoundException("Pairing invitation not found"));
    }

    private Device device(ResultSet row) throws SQLException {
        UUID id = uuid(row, "id");
        List<UUID> projects = rows("SELECT project_id FROM access_device_projects WHERE device_id=? ORDER BY ordinal",
                r -> uuid(r, "project_id"), id);
        return new Device(id, row.getString("name"), Role.valueOf(row.getString("role")), projects,
                instant(row, "created_at"), instant(row, "expires_at"), instant(row, "revoked_at"), instant(row, "last_seen_at"),
                row.getInt("allow_task_creation") == 1);
    }

    private InvitationView invitation(ResultSet row) throws SQLException {
        UUID id = uuid(row, "id");
        List<UUID> projects = rows("SELECT project_id FROM access_invitation_projects WHERE invitation_id=? ORDER BY ordinal",
                r -> uuid(r, "project_id"), id);
        return new InvitationView(id, row.getString("name"), Role.valueOf(row.getString("role")), projects,
                instant(row, "created_at"), instant(row, "expires_at"), row.getInt("session_seconds"),
                instant(row, "consumed_at"), instant(row, "revoked_at"), uuid(row, "device_id"),
                row.getInt("allow_task_creation") == 1);
    }

    private AuditEntry audit(ResultSet row) throws SQLException {
        return new AuditEntry(row.getLong("sequence"), uuid(row, "id"), uuid(row, "device_id"),
                AuditAction.valueOf(row.getString("action")), uuid(row, "resource_id"),
                AuditOutcome.valueOf(row.getString("outcome")), instant(row, "created_at"), instant(row, "completed_at"));
    }

    private static UUID uuid(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : Instant.parse(value);
    }

    private int update(String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = db.prepareStatement(sql)) {
            bind(statement, values);
            return statement.executeUpdate();
        }
    }

    private <T> List<T> rows(String sql, Row<T> mapper, Object... values) throws SQLException {
        try (PreparedStatement statement = db.prepareStatement(sql)) {
            bind(statement, values);
            try (ResultSet result = statement.executeQuery()) {
                List<T> rows = new ArrayList<>();
                while (result.next()) rows.add(mapper.read(result));
                return List.copyOf(rows);
            }
        }
    }

    private <T> Optional<T> one(String sql, Row<T> mapper, Object... values) throws SQLException {
        List<T> valuesFound = rows(sql, mapper, values);
        return valuesFound.isEmpty() ? Optional.empty() : Optional.of(valuesFound.getFirst());
    }

    private static void bind(PreparedStatement statement, Object... values) throws SQLException {
        for (int index = 0; index < values.length; index++) {
            Object value = values[index];
            if (value instanceof Instant time) value = TIME.format(time);
            else if (value instanceof UUID || value instanceof Enum<?>) value = value.toString();
            statement.setObject(index + 1, value);
        }
    }

    private <T> T read(Sql<T> action) {
        try { return action.run(); }
        catch (SQLException failure) { throw new StoreException("Cannot read remote human access state", failure); }
    }

    private <T> T tx(Sql<T> action) {
        try {
            if (!db.getAutoCommit()) throw new StoreException("Remote access requires its own store transaction");
            db.setAutoCommit(false);
            try {
                T result = action.run();
                db.commit();
                return result;
            } catch (SQLException | RuntimeException failure) {
                try { db.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                throw failure;
            } finally { db.setAutoCommit(true); }
        } catch (SQLException failure) { throw new StoreException("Cannot persist remote human access state", failure); }
    }

    private static void hash(String value) {
        if (value == null || !value.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("A credential digest is required");
    }

    private static void page(int limit, long offset) {
        if (limit < 1 || limit > 1000 || offset < 0) throw new IllegalArgumentException("Invalid remote access page");
    }

    @FunctionalInterface private interface Sql<T> { T run() throws SQLException; }
    @FunctionalInterface private interface Row<T> { T read(ResultSet result) throws SQLException; }
}
