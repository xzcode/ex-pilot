package io.execvori.storage;

import static io.execvori.control.access.RemoteAccessProtocol.*;
import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.ExecutionService;
import io.execvori.control.access.RemoteAccessException;
import io.execvori.control.access.RemoteAccessService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RemoteTaskMigrationTest {
    @TempDir Path directory;

    @Test void exactSchemaFourteenKeepsOldInvitationAndDeviceAuthorityAuditCursorsAndVerifiedSnapshot() throws Exception {
        Path database = directory.resolve("schema-fourteen.db");
        UUID project = UUID.randomUUID(), session = UUID.randomUUID(), invitation = UUID.randomUUID(),
                pendingInvitation = UUID.randomUUID(), device = UUID.randomUUID();
        UUID createdAudit = UUID.randomUUID(), pairedAudit = UUID.randomUUID(), requestedAudit = UUID.randomUUID();
        Instant now = Instant.now(), expires = now.plusSeconds(600);
        String credential = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        byte[] tokenBytes = new byte[32]; tokenBytes[0] = 1;
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);
        List<String> names = List.of("V001__execution_store.sql", "V002__workspace_execution.sql",
                "V003__managed_worktrees.sql", "V004__native_checkpoints.sql", "V005__workflows.sql",
                "V006__remote_workers.sql", "V007__remote_access.sql", "V008__engineering.sql", "V009__team_governance.sql",
                "V010__workbench_followups.sql", "V011__harness_project_memory.sql", "V012__workflow_collaboration.sql",
                "V013__session_attachments.sql", "V014__run_image_attachments.sql");
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database.toUri()); var statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys=ON");
            statement.execute("CREATE TABLE schema_migrations(version INTEGER PRIMARY KEY,name TEXT NOT NULL,checksum TEXT NOT NULL,applied_at TEXT NOT NULL)");
            int version = 0;
            for (String name : names) {
                byte[] bytes;
                try (var resource = SchemaMigrator.class.getResourceAsStream("/db/migration/" + name)) { bytes = resource.readAllBytes(); }
                for (String sql : new String(bytes, StandardCharsets.UTF_8).split(";")) if (!sql.isBlank()) statement.execute(sql);
                execute(connection, "INSERT INTO schema_migrations VALUES(?,?,?,?)", ++version, name, sha256(bytes), now);
            }
            statement.execute("PRAGMA user_version=14");
            execute(connection, "INSERT INTO projects VALUES(?,?,?,?)", project, "Existing project", directory, now);
            execute(connection, "INSERT INTO sessions VALUES(?,?,?,?)", session, project, "stub", now);
            execute(connection, "INSERT INTO access_invitations(id,name,role,token_hash,created_at,expires_at,session_seconds) VALUES(?,?,'OPERATOR',?,?,?,600)",
                    invitation, "Paired old invitation", "7".repeat(64), now, expires);
            execute(connection, "INSERT INTO access_invitations(id,name,role,token_hash,created_at,expires_at,session_seconds) VALUES(?,?,'OPERATOR',?,?,?,600)",
                    pendingInvitation, "Pending old invitation", sha256(("execvori-human-invitation-v1\0" + token).getBytes(StandardCharsets.US_ASCII)), now, expires);
            execute(connection, "INSERT INTO access_invitation_projects VALUES(?,?,0)", invitation, project);
            execute(connection, "INSERT INTO access_invitation_projects VALUES(?,?,0)", pendingInvitation, project);
            execute(connection, "INSERT INTO access_devices(id,invitation_id,name,role,credential_hash,created_at,expires_at,last_seen_at) VALUES(?,?,'Old phone','OPERATOR',?,?,?,?)",
                    device, invitation, sha256(("execvori-human-session-v1\0" + credential).getBytes(StandardCharsets.US_ASCII)), now, expires, now);
            execute(connection, "INSERT INTO access_device_projects VALUES(?,?,0)", device, project);
            execute(connection, "UPDATE access_invitations SET consumed_at=?,device_id=? WHERE id=?", now, device, invitation);
            execute(connection, "INSERT INTO access_audit VALUES(7,?,NULL,'INVITATION_CREATED',?,'SUCCEEDED',?,?)", createdAudit, invitation, now, now);
            execute(connection, "INSERT INTO access_audit VALUES(11,?,?,'PAIRED',?,'SUCCEEDED',?,?)", pairedAudit, device, invitation, now, now);
            execute(connection, "INSERT INTO access_audit VALUES(39,?,?,'RUN_CANCEL',?,'REQUESTED',?,NULL)", requestedAudit, device, UUID.randomUUID(), now);
            // SQLite's append cursor can be ahead of retained rows; migration must never reuse it.
            execute(connection, "INSERT INTO access_audit VALUES(99,?,?,'ACCESS_DENIED',NULL,'DENIED',?,?)", UUID.randomUUID(), device, now, now);
            statement.execute("DELETE FROM access_audit WHERE sequence=99");
        }
        try (var store = new SqliteExecutionStore(database); var executions = new ExecutionService(store, 1)) {
            assertEquals(15, store.schemaVersion());
            var backup = store.upgradeBackup().orElseThrow();
            assertEquals(14, backup.schemaVersion());
            var snapshot = StorageMaintenance.inspect(Path.of(backup.file()));
            assertEquals(14, snapshot.schemaVersion()); assertTrue(snapshot.recoveryQuarantined());
            var access = new RemoteAccessService(store, executions);
            var retained = access.authenticate(credential);
            assertEquals(device, retained.id()); assertEquals(Role.OPERATOR, retained.role());
            assertEquals(List.of(project), retained.projectIds()); assertFalse(retained.allowTaskCreation());
            assertTrue(access.invitations(100, 0).stream().noneMatch(InvitationView::allowTaskCreation));
            var audit = access.audit(100, 0);
            assertEquals(List.of(39L, 11L, 7L), audit.stream().map(AuditEntry::sequence).toList());
            assertEquals(List.of(requestedAudit, pairedAudit, createdAudit), audit.stream().map(AuditEntry::id).toList());
            assertEquals(AuditOutcome.REQUESTED, audit.getFirst().outcome()); assertNull(audit.getFirst().completedAt());
            var paired = access.pair(token);
            assertFalse(paired.device().allowTaskCreation(), "A pending old invitation cannot acquire task authority on upgrade");
            assertEquals(100, access.audit(100, 0).getFirst().sequence());
            assertEquals(403, assertThrows(RemoteAccessException.class,
                    () -> access.startTask(credential, session, "No implicit upgrade", UUID.randomUUID())).status());
            assertTrue(executions.runs(session, 100, 0).isEmpty());
        }
        try (var store = new SqliteExecutionStore(database); var executions = new ExecutionService(store, 1)) {
            assertTrue(store.upgradeBackup().isEmpty());
            var access = new RemoteAccessService(store, executions);
            assertFalse(access.authenticate(credential).allowTaskCreation());
            assertEquals(39, access.audit(100, 0).stream().filter(a -> a.id().equals(requestedAudit)).findFirst().orElseThrow().sequence());
        }
    }

    private static void execute(Connection connection, String sql, Object... arguments) throws Exception {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < arguments.length; i++) {
                Object value = arguments[i];
                statement.setObject(i + 1, value instanceof Number ? value : value.toString());
            }
            statement.executeUpdate();
        }
    }
    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
