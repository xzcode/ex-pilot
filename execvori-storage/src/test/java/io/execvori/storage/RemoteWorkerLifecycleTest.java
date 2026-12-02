package io.execvori.storage;

import static io.execvori.control.remote.RemoteProtocol.*;
import static org.junit.jupiter.api.Assertions.*;
import io.execvori.control.ExecutionService;
import io.execvori.control.remote.RemoteCoordinator;
import io.execvori.control.remote.RemoteRuntime;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.domain.*;
import io.execvori.runtime.spi.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class RemoteWorkerLifecycleTest {
    @TempDir Path temporary;

    @Test
    void enrollmentResponseCanBeRecoveredButDifferentCredentialsExpiryAndRevocationAreRejected() throws Exception {
        try(var f=new Fixture()) {
            assertEquals(f.worker.id(),f.coordinator.enroll(f.enrollment.token(),f.credential).id());
            assertThrows(SecurityException.class,()->f.coordinator.enroll(f.enrollment.token(),RemoteCoordinator.newSecret()));
            String expired=RemoteCoordinator.newSecret();
            f.store.createRemoteEnrollment(UUID.randomUUID(),"expired",RemoteCoordinator.digest(expired),Instant.now().minusSeconds(1),Instant.now().minusSeconds(60));
            assertThrows(SecurityException.class,()->f.coordinator.enroll(expired,RemoteCoordinator.newSecret()));
            try(var db=DriverManager.getConnection("jdbc:sqlite:"+f.database);var sql=db.createStatement();var rows=sql.executeQuery("SELECT credential_hash FROM remote_workers")) {
                assertTrue(rows.next()); assertEquals(RemoteCoordinator.digest(f.credential),rows.getString(1)); assertNotEquals(f.credential,rows.getString(1));
            }
            f.coordinator.revoke(f.worker.id());
            assertThrows(SecurityException.class,()->f.coordinator.poll(f.credential,f.boot));
            assertThrows(SecurityException.class,()->f.coordinator.enroll(f.enrollment.token(),f.credential));
        }
    }

    @Test
    void credentialsBootAndLeaseGenerationCannotBorrowAnotherWorkersAuthority() throws Exception {
        try(var f=new Fixture()) {
            Lease lease=f.active();
            var enrollment=f.coordinator.createEnrollment("second",600);String key=RemoteCoordinator.newSecret();
            var other=f.coordinator.enroll(enrollment.token(),key);UUID boot=UUID.randomUUID();
            f.coordinator.hello(key,boot,List.of(new Workspace("other","/other",List.of("stub"))));
            assertThrows(SecurityException.class,()->f.coordinator.heartbeat(key,boot,lease.id(),lease.generation()));
            assertThrows(SecurityException.class,()->f.coordinator.frame(f.credential,UUID.randomUUID(),lease.id(),lease.generation(),Frame.event(1,new EventPayload.TextDelta("wrong boot"))));
            assertThrows(SecurityException.class,()->f.coordinator.heartbeat(f.credential,f.boot,lease.id(),lease.generation()+1));
            assertEquals(0,f.store.findRemoteLease(lease.id()).orElseThrow().lastSequence());
            assertNotEquals(other.id(),lease.workerId());
        }
    }

    @Test
    void singleWorkerOwnershipAndUniqueWorkspaceBindingSurviveUncertaintyAndReopen() throws Exception {
        UUID leaseId,runId;
        Path database;
        try(var f=new Fixture()) {
            Lease lease=f.active();leaseId=lease.id();runId=lease.runId();database=f.database;
            Project second=f.project("second");
            assertThrows(StoreConflictException.class,()->f.coordinator.bind(second.id(),f.worker.id(),"src","stub"));
            f.coordinator.bind(second.id(),f.worker.id(),"other","stub");
            Session session=f.store.createSession(new Session(UUID.randomUUID(),second.id(),"remote",Instant.now()));
            UUID run=f.claim(second,session);
            assertTrue(f.store.createRemoteLease(run,second.id(),"task",Instant.now(),Duration.ofSeconds(30)).isEmpty());
            f.store.uncertainRemoteLease(lease.id(),"Lost worker",Instant.now());
            assertTrue(f.store.createRemoteLease(run,second.id(),"task",Instant.now(),Duration.ofSeconds(30)).isEmpty());
            assertThrows(StoreConflictException.class,()->f.coordinator.bind(f.project.id(),f.worker.id(),"src","native-api"));
        }
        try(var reopened=new SqliteExecutionStore(database)) {
            assertEquals(LeaseState.UNCERTAIN,reopened.findRemoteLease(leaseId).orElseThrow().state());
            reopened.recoverInterrupted(Instant.now());
            assertEquals(RunState.PAUSED,reopened.findRun(runId).orElseThrow().run().state());
            assertTrue(reopened.findWorkspaceGuard(reopened.findRemoteLease(leaseId).orElseThrow().projectId()).isPresent());
        }
    }

    @Test
    void heartbeatExpiryFreezesLeaseWithoutReplayingAndRetainsGuardUntilExplicitReconciliation() throws Exception {
        try(var f=new Fixture()) {
            Lease lease=f.active();
            f.store.expireRemoteLeases(Instant.now().plusSeconds(31));
            assertEquals(LeaseState.UNCERTAIN,f.coordinator.heartbeat(f.credential,f.boot,lease.id(),lease.generation()).state());
            assertNull(f.coordinator.poll(f.credential,f.boot).lease());
            assertTrue(f.store.findWorkspaceGuard(f.project.id()).isPresent());
            assertThrows(StoreConflictException.class,()->f.coordinator.reconcile(lease.id(),true));
            f.store.pauseRun(lease.runId(),"Transport expired",Instant.now());
            assertThrows(IllegalArgumentException.class,()->f.coordinator.reconcile(lease.id(),false));
            assertEquals(LeaseState.RECONCILED,f.coordinator.reconcile(lease.id(),true).state());
            assertEquals(LeaseState.RECONCILED,f.coordinator.reconcile(lease.id(),true).state());
            assertTrue(f.store.findWorkspaceGuard(f.project.id()).isPresent(),"Remote reconciliation alone must not silently remove the local guard");
        }
    }

    @Test
    void workerBootChangeAndControllerRestartFreezeEvenDeliveredWork() throws Exception {
        try(var f=new Fixture()) {
            Lease lease=f.active();
            f.coordinator.hello(f.credential,UUID.randomUUID(),f.workspaces);
            assertEquals(LeaseState.UNCERTAIN,f.coordinator.lease(lease.id()).state());
            assertThrows(SecurityException.class,()->f.coordinator.heartbeat(f.credential,f.boot,lease.id(),lease.generation()));
        }
        try(var f=new Fixture()) {
            Lease lease=f.active();
            new RemoteCoordinator(f.store,f.store,Duration.ofSeconds(30));
            assertEquals(LeaseState.UNCERTAIN,f.coordinator.lease(lease.id()).state());
            assertNull(f.coordinator.poll(f.credential,f.boot).lease());
        }
    }

    @Test
    void committedFrameReplayIsIdempotentButChangedReplayOrGapDurablyFreezesLease() throws Exception {
        try(var f=new Fixture()) {
            Lease lease=f.active();Frame frame=Frame.event(1,new EventPayload.TextDelta("retained 中文"));
            assertEquals(1,f.coordinator.frame(f.credential,f.boot,lease.id(),lease.generation(),frame).lastSequence());
            assertEquals(1,f.coordinator.frame(f.credential,f.boot,lease.id(),lease.generation(),frame).lastSequence());
            assertEquals(1,f.store.remoteFrames(lease.id(),0,100).size());
            assertEquals(LeaseState.UNCERTAIN,f.coordinator.frame(f.credential,f.boot,lease.id(),lease.generation(),Frame.event(1,new EventPayload.TextDelta("different"))).state());
            assertEquals("retained 中文",((EventPayload.TextDelta)f.store.remoteFrames(lease.id(),0,100).getFirst().frame().payload()).text());
        }
        try(var f=new Fixture()) {
            Lease lease=f.active();
            assertEquals(LeaseState.UNCERTAIN,f.coordinator.frame(f.credential,f.boot,lease.id(),lease.generation(),Frame.event(2,new EventPayload.TextDelta("gap"))).state());
            assertEquals(0,f.store.findRemoteLease(lease.id()).orElseThrow().lastSequence());
        }
    }

    @Test
    void frameAckIsNotReturnedWhenPersistenceFailsAndSequenceRemainsReusable() throws Exception {
        try(var f=new Fixture()) {
            Lease lease=f.active();Frame frame=Frame.event(1,new EventPayload.TextDelta("one"));
            try(var db=DriverManager.getConnection("jdbc:sqlite:"+f.database);var sql=db.createStatement()) {
                sql.execute("CREATE TRIGGER reject_remote_frame BEFORE INSERT ON remote_frames BEGIN SELECT RAISE(ABORT,'fault'); END");
            }
            assertThrows(StoreException.class,()->f.coordinator.frame(f.credential,f.boot,lease.id(),lease.generation(),frame));
            assertEquals(0,f.store.findRemoteLease(lease.id()).orElseThrow().lastSequence());
            assertTrue(f.store.remoteFrames(lease.id(),0,100).isEmpty());
            try(var db=DriverManager.getConnection("jdbc:sqlite:"+f.database);var sql=db.createStatement()) { sql.execute("DROP TRIGGER reject_remote_frame"); }
            assertEquals(1,f.coordinator.frame(f.credential,f.boot,lease.id(),lease.generation(),frame).lastSequence());
        }
    }

    @Test
    void approvalMustMatchRetainedRequestAndCannotBeSilentlySkipped() throws Exception {
        try(var f=new Fixture()) {
            Lease lease=f.active();
            f.coordinator.frame(f.credential,f.boot,lease.id(),lease.generation(),Frame.approval(1,new RuntimeApproval("write-1","write","Review exact content")));
            assertThrows(StoreConflictException.class,()->f.store.saveRemoteDecision(lease.id(),new Decision(1,"different",true)));
            f.store.saveRemoteDecision(lease.id(),new Decision(1,"write-1",true));
            assertEquals(List.of(new Decision(1,"write-1",true)),f.coordinator.heartbeat(f.credential,f.boot,lease.id(),lease.generation()).decisions());
            assertThrows(StoreConflictException.class,()->f.store.saveRemoteDecision(lease.id(),new Decision(1,"write-1",false)));
        }
        try(var f=new Fixture()) {
            Lease lease=f.active();
            f.coordinator.frame(f.credential,f.boot,lease.id(),lease.generation(),Frame.approval(1,new RuntimeApproval("write-1","write","Review")));
            assertEquals(LeaseState.UNCERTAIN,f.coordinator.frame(f.credential,f.boot,lease.id(),lease.generation(),Frame.finished(2,RunState.SUCCEEDED,"Skipped review",true)).state());
        }
    }

    @Test
    void finishedReceiptHoldsWorkerUntilLocalTerminalCommitAndReplaysAfterAcknowledgementLoss() throws Exception {
        try(var f=new Fixture()) {
            Lease lease=f.active();Frame finished=Frame.finished(1,RunState.SUCCEEDED,"Remote resources stopped",true);
            assertEquals(LeaseState.FINISHED,f.coordinator.frame(f.credential,f.boot,lease.id(),lease.generation(),finished).state());
            assertEquals(LeaseState.FINISHED,f.coordinator.heartbeat(f.credential,f.boot,lease.id(),lease.generation()).state());
            assertEquals(0,f.coordinator.heartbeat(f.credential,f.boot,lease.id(),lease.generation()).leaseSeconds());
            Project next=f.project("next");f.coordinator.bind(next.id(),f.worker.id(),"other","stub");
            Session nextSession=f.store.createSession(new Session(UUID.randomUUID(),next.id(),"remote",Instant.now()));UUID nextRun=f.claim(next,nextSession);
            assertTrue(f.store.createRemoteLease(nextRun,next.id(),"task",Instant.now(),Duration.ofSeconds(30)).isEmpty());
            f.store.append(lease.runId(),UUID.randomUUID(),"remote",EventType.RUN_FINISHED,new EventPayload.RunFinished(RunState.SUCCEEDED,"Remote resources stopped"),RunState.RUNNING,RunState.SUCCEEDED,Instant.now());
            assertEquals(1,f.store.findRemoteLease(lease.id()).orElseThrow().processedSequence());
            assertTrue(f.store.createRemoteLease(nextRun,next.id(),"task",Instant.now(),Duration.ofSeconds(30)).isPresent());
            assertEquals(LeaseState.FINISHED,f.coordinator.frame(f.credential,f.boot,lease.id(),lease.generation(),finished).state());
        }
    }

    @Test
    void unconfirmedCleanupAndRevokeOrCancelBeforePublicationCannotReleaseGuardAsSuccess() throws Exception {
        try(var f=new Fixture()) {
            Lease lease=f.active();
            assertEquals(LeaseState.UNCERTAIN,f.coordinator.frame(f.credential,f.boot,lease.id(),lease.generation(),Frame.finished(1,RunState.SUCCEEDED,"unconfirmed",false)).state());
            assertTrue(f.store.findWorkspaceGuard(f.project.id()).isPresent());
        }
        try(var f=new Fixture()) {
            Lease lease=f.active();
            f.coordinator.frame(f.credential,f.boot,lease.id(),lease.generation(),Frame.finished(1,RunState.SUCCEEDED,"stopped",true));
            f.coordinator.revoke(f.worker.id());
            assertEquals(LeaseState.UNCERTAIN,f.store.findRemoteLease(lease.id()).orElseThrow().state());
            assertThrows(StoreConflictException.class,()->f.store.append(lease.runId(),UUID.randomUUID(),"remote",EventType.RUN_FINISHED,new EventPayload.RunFinished(RunState.SUCCEEDED,"late success"),RunState.RUNNING,RunState.SUCCEEDED,Instant.now()));
            assertTrue(f.store.findWorkspaceGuard(f.project.id()).isPresent());
        }
        try(var f=new Fixture()) {
            Lease lease=f.active();
            f.coordinator.frame(f.credential,f.boot,lease.id(),lease.generation(),Frame.finished(1,RunState.SUCCEEDED,"stopped",true));
            f.store.requestCancellation(lease.runId(),Instant.now());
            assertThrows(StoreConflictException.class,()->f.store.append(lease.runId(),UUID.randomUUID(),"remote",EventType.RUN_FINISHED,new EventPayload.RunFinished(RunState.SUCCEEDED,"late success"),RunState.RUNNING,RunState.SUCCEEDED,Instant.now()));
            f.store.append(lease.runId(),UUID.randomUUID(),"remote",EventType.RUN_FINISHED,new EventPayload.RunFinished(RunState.CANCELED,"Stopped after cancellation"),RunState.RUNNING,RunState.CANCELED,Instant.now());
            assertFalse(f.store.findWorkspaceGuard(f.project.id()).isPresent());
        }
    }

    @Test
    void catalogueChangesInvalidateReviewedBindingsAndIdlePollKeepsLiveness() throws Exception {
        try(var f=new Fixture()) {
            Instant old=f.coordinator.worker(f.worker.id()).lastSeenAt();
            assertNull(f.coordinator.poll(f.credential,f.boot).lease());
            assertFalse(f.coordinator.worker(f.worker.id()).lastSeenAt().isBefore(old));
            f.coordinator.hello(f.credential,f.boot,List.of(new Workspace("src","/worker/replaced",List.of("stub"))));
            UUID run=f.claim(f.project,f.session);
            assertThrows(StoreConflictException.class,()->f.store.createRemoteLease(run,f.project.id(),"task",Instant.now(),Duration.ofSeconds(30)));
            assertTrue(f.store.findRemoteLeaseForRun(run).isEmpty());
        }
    }

    @Test
    void cancellationAfterUnobservedExpiryCannotRenewOrReleaseTheLease() throws Exception {
        try(var f=new Fixture()) {
            Lease lease=f.active();
            // Do not call an expiry sweep first: cancellation itself must close this race.
            Lease result=f.store.cancelRemoteLease(lease.id(),lease.expiresAt().plusSeconds(1),Duration.ofSeconds(30));
            assertEquals(LeaseState.UNCERTAIN,result.state());
            assertEquals(lease.expiresAt(),result.expiresAt(),"Expired authority must not gain a fresh cancellation budget");
            assertFalse(result.cancelRequested());
            assertEquals(lease.runId(),f.store.findWorkspaceGuard(f.project.id()).orElseThrow().runId());
            assertNull(f.coordinator.poll(f.credential,f.boot).lease());
        }
    }

    @Test
    void cancellationRenewalHasAnAbsoluteStopBudgetAndLateHeartbeatCannotReactivate() throws Exception {
        try(var f=new Fixture()) {
            Lease lease=f.active();Instant now=Instant.now();
            Lease canceled=f.store.cancelRemoteLease(lease.id(),now,Duration.ofSeconds(30));
            Lease repeated=f.store.heartbeatRemote(f.worker.id(),f.boot,lease.id(),lease.generation(),now.plusSeconds(20),Duration.ofSeconds(30));
            assertEquals(canceled.expiresAt(),repeated.expiresAt());
            assertEquals(LeaseState.CANCELING,repeated.state());
            assertEquals(LeaseState.UNCERTAIN,f.store.heartbeatRemote(f.worker.id(),f.boot,lease.id(),lease.generation(),now.plusSeconds(31),Duration.ofSeconds(30)).state());
        }
    }

    @Test
    @Timeout(15)
    void remoteRuntimeUsesExistingDurableApprovalEventsAndPublishesOnlyAfterCleanup() throws Exception {
        try(var f=new Fixture();var runtime=new RemoteRuntime(f.coordinator);var executions=new ExecutionService(f.store,2,List.of(runtime))) {
            ManagedRun run=executions.startRun(f.session.id(),"task","normal");
            await(()->f.store.findRemoteLeaseForRun(run.run().id()).isPresent());
            Lease lease=f.coordinator.poll(f.credential,f.boot).lease();assertNotNull(lease);
            f.coordinator.frame(f.credential,f.boot,lease.id(),lease.generation(),Frame.event(1,new EventPayload.TextDelta("Remote text")));
            f.coordinator.frame(f.credential,f.boot,lease.id(),lease.generation(),Frame.approval(2,new RuntimeApproval("write","file write","Review remote bytes")));
            await(()->executions.run(run.run().id()).run().state()==RunState.WAITING_APPROVAL);
            executions.decide(executions.approvals(run.run().id()).getFirst().id(),true);
            await(()->!f.store.remoteDecisions(lease.id()).isEmpty());
            assertTrue(f.store.remoteDecisions(lease.id()).getFirst().approved());
            f.coordinator.frame(f.credential,f.boot,lease.id(),lease.generation(),Frame.finished(3,RunState.SUCCEEDED,"Stopped and verified",true));
            await(()->executions.run(run.run().id()).run().state()==RunState.SUCCEEDED);
            assertFalse(f.store.findWorkspaceGuard(f.project.id()).isPresent());
            assertEquals(3,f.store.findRemoteLease(lease.id()).orElseThrow().processedSequence());
            assertTrue(executions.events(run.run().id(),0,100).events().stream().anyMatch(e->e.payload() instanceof EventPayload.TextDelta t&&t.text().equals("Remote text")));
        }
    }

    @Test
    @Timeout(15)
    void transportUncertaintyPausesRealExecutionServiceAndRetainsWorkspaceOwnership() throws Exception {
        try(var f=new Fixture();var runtime=new RemoteRuntime(f.coordinator);var executions=new ExecutionService(f.store,1,List.of(runtime))) {
            ManagedRun run=executions.startRun(f.session.id(),"task","normal");
            await(()->f.store.findRemoteLeaseForRun(run.run().id()).isPresent());
            Lease lease=f.coordinator.poll(f.credential,f.boot).lease();
            f.coordinator.frame(f.credential,f.boot,lease.id(),lease.generation(),Frame.uncertain(1,"Worker stopped receiving acknowledgements"));
            await(()->executions.run(run.run().id()).run().state()==RunState.PAUSED);
            assertEquals(run.run().id(),f.store.findWorkspaceGuard(f.project.id()).orElseThrow().runId());
            assertThrows(RuntimeException.class,()->executions.startRun(f.session.id(),"retry unsafe","normal"));
            await(()->{try{executions.reconcileWorkspace(f.project.id(),run.run().id(),true);return true;}catch(StoreConflictException stopping){return false;}});
            assertEquals(LeaseState.RECONCILED,f.coordinator.lease(lease.id()).state());
            assertFalse(f.store.findWorkspaceGuard(f.project.id()).isPresent());
        }
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline=System.nanoTime()+Duration.ofSeconds(6).toNanos();
        while(!condition.getAsBoolean()) { if(System.nanoTime()>deadline)fail("Condition did not complete");Thread.sleep(10); }
    }
    private final class Fixture implements AutoCloseable {
        final Path database=temporary.resolve(UUID.randomUUID()+".db");
        final SqliteExecutionStore store=new SqliteExecutionStore(database);
        final RemoteCoordinator coordinator=new RemoteCoordinator(store,store,Duration.ofSeconds(30));
        final String credential=RemoteCoordinator.newSecret();
        final UUID boot=UUID.randomUUID();
        final Enrollment enrollment=coordinator.createEnrollment("测试 Worker",600);
        final Worker worker=coordinator.enroll(enrollment.token(),credential);
        final List<Workspace> workspaces=List.of(new Workspace("src","/worker/src",List.of("stub","native-api")),new Workspace("other","/worker/other",List.of("stub")));
        final Project project;
        final Session session;
        Fixture() throws Exception {
            coordinator.hello(credential,boot,workspaces);project=project("anchor");
            coordinator.bind(project.id(),worker.id(),"src","stub");
            session=store.createSession(new Session(UUID.randomUUID(),project.id(),"remote",Instant.now()));
        }
        Project project(String name) throws Exception {
            Path path=Files.createDirectory(temporary.resolve(name+UUID.randomUUID())).toRealPath();
            Project p=store.createProject(new Project(UUID.randomUUID(),name,path,Instant.now()));
            store.saveWorkspaceAuthorization(new WorkspaceAuthorization(p.id(),path.toString(),true,Instant.now()));return p;
        }
        UUID claim(Project p,Session s) {
            ManagedRun run=store.createRun(new ManagedRun(Run.queued(UUID.randomUUID(),s.id(),Instant.now()),"task","normal",null));
            store.claimRun(run.run().id(),p.workspace().toString(),Instant.now());return run.run().id();
        }
        Lease active() {
            UUID run=claim(project,session);store.createRemoteLease(run,project.id(),"task",Instant.now(),Duration.ofSeconds(30)).orElseThrow();
            return coordinator.poll(credential,boot).lease();
        }
        @Override public void close(){store.close();}
    }
}
