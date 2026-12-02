package io.execvori.storage;

import static io.execvori.control.remote.RemoteProtocol.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.execvori.control.remote.RemoteCoordinator;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.domain.RunState;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Accessed only while the owning SqliteExecutionStore monitor is held. */
final class RemoteSqliteRepository {
    private static final String LIVE = "('OFFERED','ACTIVE','CANCELING')";
    private static final String OWNED = "(state IN ('OFFERED','ACTIVE','CANCELING','UNCERTAIN') OR (state='FINISHED' AND processed_sequence<last_sequence))";
    private static final DateTimeFormatter TIME = new DateTimeFormatterBuilder().appendInstant(9).toFormatter();
    private final Connection db;
    private final TeamSqliteRepository teams;
    private final ObjectMapper json = new ObjectMapper();
    private final RemoteFrameCodec frames = new RemoteFrameCodec();
    RemoteSqliteRepository(Connection db, TeamSqliteRepository teams) { this.db = db; this.teams = teams; }

    void createEnrollment(UUID id, String name, String hash, Instant expires, Instant now) {
        tx(() -> { update("INSERT INTO remote_enrollments(id,name,token_hash,expires_at,created_at) VALUES(?,?,?,?,?)", id,name,hash,expires,now); return null; });
    }
    Worker enroll(String tokenHash, String credentialHash, Instant now) {
        return tx(() -> {
            var token = one("SELECT * FROM remote_enrollments WHERE token_hash=?", r -> new EnrollmentRow(
                    r.getString("name"), instant(r,"expires_at"), uuid(r,"worker_id")), tokenHash)
                    .orElseThrow(() -> new SecurityException("Enrollment is invalid or expired"));
            if (token.workerId() != null) {
                Worker previous = one("SELECT * FROM remote_workers WHERE id=? AND credential_hash=? AND revoked_at IS NULL", this::worker,
                        token.workerId(), credentialHash).orElseThrow(() -> new SecurityException("Enrollment is already consumed"));
                return previous;
            }
            if (!token.expiresAt().isAfter(now)) throw new SecurityException("Enrollment is invalid or expired");
            UUID id = UUID.randomUUID();
            update("INSERT INTO remote_workers(id,name,credential_hash,created_at,workspaces) VALUES(?,?,?,?,'[]')",id,token.name(),credentialHash,now);
            update("UPDATE remote_enrollments SET worker_id=? WHERE token_hash=? AND worker_id IS NULL", id,tokenHash);
            return requiredWorker(id);
        });
    }
    Optional<Worker> authenticate(String hash) { return read(() -> one("SELECT * FROM remote_workers WHERE credential_hash=? AND revoked_at IS NULL",this::worker,hash)); }
    List<Worker> workers(int limit,long offset) { page(limit,offset); return read(() -> rows("SELECT * FROM remote_workers ORDER BY rowid DESC LIMIT ? OFFSET ?",this::worker,limit,offset)); }
    Optional<Worker> worker(UUID id) { return read(() -> one("SELECT * FROM remote_workers WHERE id=?",this::worker,id)); }
    Worker hello(UUID id,UUID boot,List<Workspace> workspaces,Instant now) {
        return tx(() -> {
            Worker old = liveWorker(id);
            if ((old.bootId() != null && !old.bootId().equals(boot)) || (!old.workspaces().isEmpty() && !old.workspaces().equals(workspaces))) {
                update("UPDATE remote_leases SET state='UNCERTAIN',problem=? WHERE worker_id=? AND " + OWNED,
                        "Worker process identity or workspace catalogue changed",id);
            }
            update("UPDATE remote_workers SET boot_id=?,workspaces=?,last_seen_at=? WHERE id=?",boot,encode(workspaces),now,id);
            return requiredWorker(id);
        });
    }
    Worker revoke(UUID id,Instant now) {
        return tx(() -> {
            requiredWorker(id);
            update("UPDATE remote_workers SET revoked_at=COALESCE(revoked_at,?) WHERE id=?",now,id);
            update("UPDATE remote_leases SET state='UNCERTAIN',cancellation_requested_at=COALESCE(cancellation_requested_at,?),problem=? "
                    + "WHERE worker_id=? AND " + OWNED,now,"Worker credential was revoked; remote stop is unconfirmed",id);
            return requiredWorker(id);
        });
    }
    Optional<Binding> binding(UUID project) { return read(() -> one("SELECT * FROM remote_bindings WHERE project_id=?",this::binding,project)); }
    Binding bind(UUID project,UUID worker,String workspace,String runtime,Instant now) {
        return tx(() -> {
            teams.requireRemoteBinding(project,worker,runtime);
            Worker host = requiredWorker(worker);
            if (host.revokedAt() != null || host.bootId() == null) throw new StoreConflictException("Worker must be enrolled, connected and not revoked");
            Workspace allowed = workspace(host,workspace,runtime);
            if (count("SELECT COUNT(*) FROM workspace_authorizations WHERE project_id=? AND authorized=1",project) != 1)
                throw new StoreConflictException("Authorize the local scope anchor before binding a remote workspace");
            if (count("SELECT COUNT(*) FROM workspace_execution_guards WHERE project_id=?",project) != 0
                    || count("SELECT COUNT(*) FROM remote_leases WHERE project_id=? AND " + OWNED,project) != 0
                    || count("SELECT COUNT(*) FROM runs r JOIN sessions s ON s.id=r.session_id WHERE s.project_id=? AND r.state IN ('QUEUED','RUNNING','WAITING_APPROVAL','RECOVERING')",project) != 0)
                throw new StoreConflictException("The project has active or unresolved execution");
            long revision = one("SELECT revision FROM remote_bindings WHERE project_id=?",r -> r.getLong(1),project).orElse(0L) + 1;
            update("INSERT INTO remote_bindings(project_id,worker_id,workspace_id,runtime_id,workspace_identity,revision,created_at) VALUES(?,?,?,?,?,?,?) "
                    + "ON CONFLICT(project_id) DO UPDATE SET worker_id=excluded.worker_id,workspace_id=excluded.workspace_id,runtime_id=excluded.runtime_id,"
                    + "workspace_identity=excluded.workspace_identity,revision=excluded.revision,created_at=excluded.created_at",project,worker,workspace,runtime,identity(allowed),revision,now);
            return one("SELECT * FROM remote_bindings WHERE project_id=?",this::binding,project).orElseThrow();
        });
    }
    Optional<Lease> offer(UUID run,UUID project,String prompt,Instant now,Duration duration) {
        return tx(() -> {
            var existing = one("SELECT * FROM remote_leases WHERE run_id=?",this::lease,run);
            if (existing.isPresent()) return existing;
            if (count("SELECT COUNT(*) FROM runs r JOIN sessions s ON s.id=r.session_id "
                    + "JOIN workspace_execution_guards g ON g.run_id=r.id AND g.project_id=s.project_id "
                    + "JOIN workspace_authorizations a ON a.project_id=s.project_id AND a.authorized=1 AND a.workspace=g.workspace "
                    + "WHERE r.id=? AND s.project_id=? AND s.runtime_id='remote' AND r.state='RUNNING' AND r.cancellation_requested_at IS NULL "
                    + "AND r.prompt=? AND NOT EXISTS(SELECT 1 FROM workflow_nodes n WHERE n.run_id=r.id)",run,project,prompt) != 1)
                throw new StoreConflictException("Remote delivery requires the matching claimed, authorized independent run");
            Binding binding = one("SELECT * FROM remote_bindings WHERE project_id=?",this::binding,project)
                    .orElseThrow(() -> new StoreConflictException("Project has no remote workspace binding"));
            teams.requireRemoteBinding(project,binding.workerId(),binding.runtimeId());
            Worker worker = requiredWorker(binding.workerId());
            if (worker.revokedAt() != null || worker.bootId() == null || worker.lastSeenAt() == null
                    || worker.lastSeenAt().isBefore(now.minus(duration))) throw new StoreConflictException("Bound worker is offline or revoked");
            Workspace allowed = workspace(worker,binding.workspaceId(),binding.runtimeId());
            String storedIdentity = one("SELECT workspace_identity FROM remote_bindings WHERE project_id=?",r -> r.getString(1),project).orElseThrow();
            if (!storedIdentity.equals(identity(allowed))) throw new StoreConflictException("Worker workspace changed; explicitly review and renew the binding");
            if (count("SELECT COUNT(*) FROM remote_leases WHERE worker_id=? AND " + OWNED,worker.id()) != 0) return Optional.empty();
            long generation = one("SELECT COALESCE(MAX(generation),0)+1 FROM remote_leases",r -> r.getLong(1)).orElseThrow();
            UUID id = UUID.randomUUID();
            update("INSERT INTO remote_leases(id,run_id,project_id,worker_id,boot_id,workspace_id,runtime_id,binding_revision,generation,prompt,state,created_at,expires_at) "
                    + "VALUES(?,?,?,?,?,?,?,?,?,?,'OFFERED',?,?)",id,run,project,worker.id(),worker.bootId(),binding.workspaceId(),binding.runtimeId(),binding.revision(),generation,prompt,now,now.plus(duration));
            return one("SELECT * FROM remote_leases WHERE id=?",this::lease,id);
        });
    }
    Optional<Lease> poll(UUID workerId,UUID boot,Instant now,Duration duration) {
        return tx(() -> {
            checkBoot(workerId,boot); expire(now);
            update("UPDATE remote_workers SET last_seen_at=? WHERE id=?",now,workerId);
            var found = one("SELECT * FROM remote_leases WHERE worker_id=? AND boot_id=? AND state IN " + LIVE + " ORDER BY generation LIMIT 1",this::lease,workerId,boot);
            if (found.isEmpty()) return found;
            Lease lease = found.get();
            if (lease.state() == LeaseState.OFFERED) {
                // A retained offer is not authority to start after local governance changed.
                // Keep its identity/evidence and expiry; active cleanup is never blocked here.
                try { teams.requireRemoteBinding(lease.projectId(),lease.workerId(),lease.runtimeId()); }
                catch (StoreConflictException denied) { return Optional.empty(); }
                update("UPDATE remote_leases SET state='ACTIVE' WHERE id=?",lease.id());
            }
            renew(lease.id(),now,duration);
            return one("SELECT * FROM remote_leases WHERE id=?",this::lease,lease.id());
        });
    }
    Lease heartbeat(UUID workerId,UUID boot,UUID leaseId,long generation,Instant now,Duration duration) {
        return tx(() -> {
            owned(workerId,boot,leaseId,generation); expire(now);
            update("UPDATE remote_workers SET last_seen_at=? WHERE id=?",now,workerId);
            Lease lease = requiredLease(leaseId);
            if (lease.state() == LeaseState.ACTIVE || lease.state() == LeaseState.CANCELING) renew(leaseId,now,duration);
            return requiredLease(leaseId);
        });
    }
    FrameAck append(UUID workerId,UUID boot,UUID leaseId,long generation,Frame frame,Instant now) {
        String canonical = frames.encode(frame); String hash = RemoteCoordinator.digest(canonical);
        int bytes = canonical.getBytes(StandardCharsets.UTF_8).length;
        return tx(() -> {
            owned(workerId,boot,leaseId,generation); expire(now); Lease lease = requiredLease(leaseId);
            var old = one("SELECT sha256,content FROM remote_frames WHERE lease_id=? AND sequence=?",r -> List.of(r.getString(1),r.getString(2)),leaseId,frame.sequence());
            if (old.isPresent()) {
                if (hash.equals(old.get().getFirst()) && canonical.equals(old.get().get(1))) return new FrameAck(frame.sequence(),lease.lastSequence(),lease.state());
                if (lease.state() == LeaseState.FINISHED || lease.state() == LeaseState.RECONCILED)
                    throw new StoreConflictException("A retained terminal frame cannot be replaced");
                uncertain(leaseId,"Conflicting replay of a committed remote frame");
                return new FrameAck(frame.sequence(),lease.lastSequence(),LeaseState.UNCERTAIN);
            }
            if (lease.state() != LeaseState.ACTIVE && lease.state() != LeaseState.CANCELING)
                return new FrameAck(frame.sequence(),lease.lastSequence(),lease.state());
            long retained = one("SELECT retained_bytes FROM remote_leases WHERE id=?",r -> r.getLong(1),leaseId).orElseThrow();
            if (frame.sequence() != lease.lastSequence()+1 || retained+bytes > 8_388_608L) {
                uncertain(leaseId,"Remote frame order or retained-output budget is invalid");
                return new FrameAck(frame.sequence(),lease.lastSequence(),LeaseState.UNCERTAIN);
            }
            if (frame.kind() == FrameKind.APPROVAL && lease.cancelRequested()) {
                uncertain(leaseId,"Worker requested new authority after cancellation");
                return new FrameAck(frame.sequence(),lease.lastSequence(),LeaseState.UNCERTAIN);
            }
            // A worker cannot skip a durable approval by reporting completion while it waits.
            if (frame.kind() == FrameKind.FINISHED && !lease.cancelRequested() && unresolvedApproval(leaseId)) {
                uncertain(leaseId,"Worker completed before its pending approval was resolved");
                return new FrameAck(frame.sequence(),lease.lastSequence(),LeaseState.UNCERTAIN);
            }
            update("INSERT INTO remote_frames(lease_id,sequence,content,sha256,received_at) VALUES(?,?,?,?,?)",leaseId,frame.sequence(),canonical,hash,now);
            update("UPDATE remote_leases SET last_sequence=?,retained_bytes=retained_bytes+? WHERE id=?",frame.sequence(),bytes,leaseId);
            if (frame.kind() == FrameKind.UNCERTAIN || (frame.kind() == FrameKind.FINISHED && !frame.cleanupConfirmed()))
                uncertain(leaseId,"Worker could not confirm process and operation cleanup");
            else if (frame.kind() == FrameKind.FINISHED) update("UPDATE remote_leases SET state='FINISHED' WHERE id=?",leaseId);
            Lease current = requiredLease(leaseId);
            return new FrameAck(frame.sequence(),current.lastSequence(),current.state());
        });
    }
    List<Lease> leases(UUID worker,int limit,long offset) {
        page(limit,offset); return read(() -> worker == null
                ? rows("SELECT * FROM remote_leases ORDER BY generation DESC LIMIT ? OFFSET ?",this::lease,limit,offset)
                : rows("SELECT * FROM remote_leases WHERE worker_id=? ORDER BY generation DESC LIMIT ? OFFSET ?",this::lease,worker,limit,offset));
    }
    Optional<Lease> lease(UUID id) { return read(() -> one("SELECT * FROM remote_leases WHERE id=?",this::lease,id)); }
    Optional<Lease> leaseForRun(UUID id) { return read(() -> one("SELECT * FROM remote_leases WHERE run_id=?",this::lease,id)); }
    List<StoredFrame> frames(UUID id,long after,int limit) {
        page(limit,after); return read(() -> rows("SELECT * FROM remote_frames WHERE lease_id=? AND sequence>? ORDER BY sequence LIMIT ?",r -> {
            String content=r.getString("content");
            if (!RemoteCoordinator.digest(content).equals(r.getString("sha256"))) throw new StoreException("Remote frame checksum changed");
            return new StoredFrame(frames.decode(content),instant(r,"received_at"));
        },id,after,limit));
    }
    void processed(UUID id,long sequence) {
        tx(() -> {
            Lease lease=requiredLease(id);
            if (sequence <= lease.processedSequence()) return null;
            if (sequence != lease.processedSequence()+1 || sequence > lease.lastSequence()) throw new StoreConflictException("Remote publication sequence is invalid");
            update("UPDATE remote_leases SET processed_sequence=? WHERE id=?",sequence,id); return null;
        });
    }
    void decision(UUID id,Decision decision) {
        tx(() -> {
            Lease lease=requiredLease(id);
            Frame frame=one("SELECT content FROM remote_frames WHERE lease_id=? AND sequence=?",r -> frames.decode(r.getString(1)),id,decision.frameSequence())
                    .orElseThrow(() -> new StoreNotFoundException("Remote approval frame not found"));
            if (frame.kind()!=FrameKind.APPROVAL || !frame.approval().providerRequestId().equals(decision.requestId()))
                throw new StoreConflictException("Remote approval identity does not match");
            var prior=one("SELECT * FROM remote_decisions WHERE lease_id=? AND frame_sequence=?",this::decision,id,decision.frameSequence());
            if (prior.isPresent()) {
                if (!prior.get().equals(decision)) throw new StoreConflictException("Remote approval is already resolved");
                return null;
            }
            if (decision.approved() && (lease.state()!=LeaseState.ACTIVE || !lease.expiresAt().isAfter(Instant.now()) || lease.cancelRequested()
                    || count("SELECT COUNT(*) FROM runs WHERE id=? AND cancellation_requested_at IS NULL AND state='RUNNING'",lease.runId())!=1))
                throw new StoreConflictException("Remote approval no longer belongs to active execution");
            update("INSERT INTO remote_decisions(lease_id,frame_sequence,request_id,approved) VALUES(?,?,?,?)",id,decision.frameSequence(),decision.requestId(),decision.approved()?1:0);
            return null;
        });
    }
    List<Decision> decisions(UUID id) { return read(() -> rows("SELECT * FROM remote_decisions WHERE lease_id=? ORDER BY frame_sequence",this::decision,id)); }
    Lease cancel(UUID id,Instant now,Duration duration) {
        return tx(() -> {
            // A cancellation request cannot renew authority whose lease already expired.
            // Check expiry in this same transaction before changing state or the deadline.
            expire(now);
            Lease lease=requiredLease(id);
            if (lease.state()==LeaseState.OFFERED || lease.state()==LeaseState.ACTIVE || lease.state()==LeaseState.CANCELING) {
                update("UPDATE remote_leases SET state='CANCELING',cancellation_requested_at=COALESCE(cancellation_requested_at,?) WHERE id=?",now,id);
                renew(id,now,duration);
            }
            return requiredLease(id);
        });
    }
    Lease uncertainty(UUID id,String reason) { return tx(() -> { requiredLease(id); uncertain(id,reason); return requiredLease(id); }); }
    Lease reconcile(UUID id) {
        return tx(() -> {
            Lease lease=requiredLease(id);
            if (lease.state()==LeaseState.RECONCILED) return lease;
            if ((lease.state()!=LeaseState.UNCERTAIN && lease.state()!=LeaseState.FINISHED)
                    || count("SELECT COUNT(*) FROM runs WHERE id=? AND state='PAUSED'",lease.runId())!=1)
                throw new StoreConflictException("Only inactive paused remote execution can be reconciled");
            update("UPDATE remote_leases SET state='RECONCILED',problem=? WHERE id=?","Operator confirmed the remote runtime and child tools stopped",id);
            return requiredLease(id);
        });
    }
    void recover() { tx(() -> { update("UPDATE remote_leases SET state='UNCERTAIN',problem=? WHERE " + OWNED,"Controller restarted; remote effects and cleanup require reconciliation"); return null; }); }
    void expireAll(Instant now) { tx(() -> { expire(now); return null; }); }
    private void expire(Instant now) throws SQLException {
        update("UPDATE remote_leases SET state='UNCERTAIN',problem=? WHERE state IN " + LIVE
                + " AND EXISTS(SELECT 1 FROM runs r WHERE r.id=remote_leases.run_id AND r.state NOT IN ('RUNNING','WAITING_APPROVAL'))",
                "Local run ownership changed; no further remote execution is authorized");
        update("UPDATE remote_leases SET state='CANCELING',cancellation_requested_at=(SELECT r.cancellation_requested_at FROM runs r WHERE r.id=remote_leases.run_id) "
                + "WHERE state IN ('OFFERED','ACTIVE') AND cancellation_requested_at IS NULL "
                + "AND EXISTS(SELECT 1 FROM runs r WHERE r.id=remote_leases.run_id AND r.cancellation_requested_at IS NOT NULL)");
        update("UPDATE remote_leases SET state='UNCERTAIN',problem=? WHERE state IN " + LIVE + " AND expires_at<=?","Remote lease expired; remote cleanup is unconfirmed",now);
    }
    private void uncertain(UUID id,String reason) throws SQLException {
        update("UPDATE remote_leases SET state='UNCERTAIN',problem=? WHERE id=? AND " + OWNED,reason,id);
    }
    /** Called inside the owning run/event transaction, closing cancellation/revocation races. */
    void verifyTerminal(UUID runId,RunState result) throws SQLException {
        var found=one("SELECT * FROM remote_leases WHERE run_id=?",this::lease,runId);
        if(found.isEmpty()) {
            if(result!=RunState.CANCELED) throw new StoreConflictException("Remote completion has no delivery evidence");
            return;
        }
        Lease lease=found.get(); Worker worker=requiredWorker(lease.workerId());
        if(lease.state()!=LeaseState.FINISHED || worker.revokedAt()!=null || !lease.bootId().equals(worker.bootId())
                || lease.processedSequence()!=lease.lastSequence()-1)
            throw new StoreConflictException("Remote completion ownership or publication sequence changed");
        Frame terminal=one("SELECT content FROM remote_frames WHERE lease_id=? AND sequence=?",r -> frames.decode(r.getString(1)),lease.id(),lease.lastSequence()).orElseThrow();
        boolean canceled=lease.cancelRequested() || count("SELECT COUNT(*) FROM runs WHERE id=? AND cancellation_requested_at IS NOT NULL",runId)!=0;
        if(terminal.kind()!=FrameKind.FINISHED || !terminal.cleanupConfirmed() || result!=(canceled?RunState.CANCELED:terminal.result()))
            throw new StoreConflictException("Remote completion does not match cleanup or cancellation evidence");
    }
    void publishedTerminal(UUID runId) throws SQLException {
        update("UPDATE remote_leases SET processed_sequence=last_sequence WHERE run_id=? AND state='FINISHED'",runId);
    }
    private void renew(UUID id,Instant now,Duration duration) throws SQLException {
        Instant expiry=now.plus(duration);
        Instant canceled=one("SELECT cancellation_requested_at FROM remote_leases WHERE id=?",r -> Optional.ofNullable(instant(r,"cancellation_requested_at")),id).orElseThrow().orElse(null);
        if(canceled!=null && canceled.plus(duration).isBefore(expiry)) expiry=canceled.plus(duration);
        update("UPDATE remote_leases SET expires_at=? WHERE id=?",expiry,id);
    }
    private boolean unresolvedApproval(UUID id) throws SQLException {
        List<String> pending=rows("SELECT f.content FROM remote_frames f LEFT JOIN remote_decisions d ON d.lease_id=f.lease_id AND d.frame_sequence=f.sequence WHERE f.lease_id=? AND d.frame_sequence IS NULL",r -> r.getString(1),id);
        return pending.stream().map(frames::decode).anyMatch(f -> f.kind()==FrameKind.APPROVAL);
    }
    private Lease owned(UUID worker,UUID boot,UUID id,long generation) throws SQLException {
        checkBoot(worker,boot); Lease lease=requiredLease(id);
        if(!lease.workerId().equals(worker)||!lease.bootId().equals(boot)||lease.generation()!=generation) throw new SecurityException("Worker lease identity does not match");
        return lease;
    }
    private Worker checkBoot(UUID id,UUID boot) throws SQLException {
        Worker worker=liveWorker(id);
        if(boot==null||!boot.equals(worker.bootId())) throw new SecurityException("Worker boot identity does not match");
        return worker;
    }
    private Worker liveWorker(UUID id) throws SQLException {
        Worker worker=requiredWorker(id);
        if(worker.revokedAt()!=null) throw new SecurityException("Worker authentication required");
        return worker;
    }
    private Worker requiredWorker(UUID id) throws SQLException { return one("SELECT * FROM remote_workers WHERE id=?",this::worker,id).orElseThrow(() -> new StoreNotFoundException("Worker not found")); }
    private Lease requiredLease(UUID id) throws SQLException { return one("SELECT * FROM remote_leases WHERE id=?",this::lease,id).orElseThrow(() -> new StoreNotFoundException("Remote lease not found")); }
    private Workspace workspace(Worker worker,String alias,String runtime) {
        return worker.workspaces().stream().filter(w -> w.id().equals(alias)&&w.runtimes().contains(runtime)).findFirst()
                .orElseThrow(() -> new StoreConflictException("Remote workspace/profile is not in the worker allowlist"));
    }
    private String identity(Workspace workspace) { return RemoteCoordinator.digest(encode(workspace)); }
    private String encode(Object value) {
        try{return json.writeValueAsString(value);}catch(JsonProcessingException e){throw new StoreException("Cannot encode remote metadata",e);}
    }
    private Worker worker(ResultSet r) throws SQLException {
        try{return new Worker(uuid(r,"id"),r.getString("name"),instant(r,"created_at"),instant(r,"last_seen_at"),instant(r,"revoked_at"),uuid(r,"boot_id"),
                Arrays.asList(json.readValue(r.getString("workspaces"),Workspace[].class)));}
        catch(JsonProcessingException e){throw new StoreException("Stored remote metadata is invalid",e);}
    }
    private Binding binding(ResultSet r) throws SQLException { return new Binding(uuid(r,"project_id"),uuid(r,"worker_id"),r.getString("workspace_id"),r.getString("runtime_id"),r.getLong("revision"),instant(r,"created_at")); }
    private Lease lease(ResultSet r) throws SQLException { return new Lease(uuid(r,"id"),uuid(r,"run_id"),uuid(r,"project_id"),uuid(r,"worker_id"),uuid(r,"boot_id"),r.getString("workspace_id"),r.getString("runtime_id"),
            r.getLong("binding_revision"),r.getLong("generation"),r.getString("prompt"),LeaseState.valueOf(r.getString("state")),instant(r,"created_at"),instant(r,"expires_at"),
            r.getString("cancellation_requested_at")!=null,r.getLong("last_sequence"),r.getLong("processed_sequence"),r.getString("problem")); }
    private Decision decision(ResultSet r) throws SQLException { return new Decision(r.getLong("frame_sequence"),r.getString("request_id"),r.getInt("approved")!=0); }
    private static UUID uuid(ResultSet r,String column) throws SQLException { String s=r.getString(column);return s==null?null:UUID.fromString(s); }
    private static Instant instant(ResultSet r,String column) throws SQLException { String s=r.getString(column);return s==null?null:Instant.parse(s); }
    private long count(String sql,Object...args) throws SQLException { return one(sql,r -> r.getLong(1),args).orElseThrow(); }
    private int update(String sql,Object...args) throws SQLException {try(var s=statement(sql,args)){return s.executeUpdate();}}
    private <T> Optional<T> one(String sql,Row<T> row,Object...args) throws SQLException {var list=rows(sql,row,args);return list.isEmpty()?Optional.empty():Optional.of(list.getFirst());}
    private <T> List<T> rows(String sql,Row<T> row,Object...args) throws SQLException {try(var s=statement(sql,args);var r=s.executeQuery()){List<T> values=new ArrayList<>();while(r.next())values.add(row.get(r));return List.copyOf(values);}}
    private PreparedStatement statement(String sql,Object...args) throws SQLException {
        var statement=db.prepareStatement(sql);
        try{for(int i=0;i<args.length;i++){Object v=args[i]; if(v instanceof Instant t)v=TIME.format(t);else if(v instanceof UUID)v=v.toString();statement.setObject(i+1,v);}return statement;}
        catch(SQLException|RuntimeException e){statement.close();throw e;}
    }
    private <T>T read(Work<T> work){try{return work.run();}catch(SQLException e){throw failure(e);}}
    private <T>T tx(Work<T> work){
        try{db.setAutoCommit(false);try{T result=work.run();db.commit();return result;}catch(SQLException|RuntimeException e){db.rollback();if(e instanceof SQLException sql)throw failure(sql);throw e;}finally{db.setAutoCommit(true);}}
        catch(SQLException e){throw failure(e);}
    }
    private static StoreException failure(SQLException e){return (e.getErrorCode()&255)==19?new StoreConflictException("Remote persistence constraint conflict",e):new StoreException("Remote persistence operation failed",e);}
    private static void page(int limit,long offset){if(limit<1||limit>1000||offset<0)throw new IllegalArgumentException("Invalid remote page bounds");}
    private record EnrollmentRow(String name,Instant expiresAt,UUID workerId){}
    @FunctionalInterface private interface Work<T>{T run()throws SQLException;}
    @FunctionalInterface private interface Row<T>{T get(ResultSet r)throws SQLException;}
}
