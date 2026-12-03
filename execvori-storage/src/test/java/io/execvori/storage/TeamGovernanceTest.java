package io.execvori.storage;

import static io.execvori.control.teams.TeamProtocol.*;
import static org.junit.jupiter.api.Assertions.*;
import io.execvori.control.ExecutionService;
import io.execvori.control.access.RemoteAccessException;
import io.execvori.control.access.RemoteAccessProtocol.Role;
import io.execvori.control.access.RemoteAccessService;
import io.execvori.control.remote.RemoteCoordinator;
import io.execvori.control.remote.RemoteProtocol;
import io.execvori.control.engineering.EngineeringProtocol;
import io.execvori.control.store.IdempotencyRequest;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.control.teams.TeamService;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.ManagedWorktree;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.domain.WorkspaceAuthorization;
import io.execvori.domain.Workflow;
import io.execvori.domain.WorkflowNode;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RuntimeCheckpoint;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Real storage transactions, device credentials and admission races; no provider, payment or cloud account. */
@Timeout(30)
class TeamGovernanceTest {
    @TempDir Path temporary;
    private final Instant now=Instant.parse("2026-12-02T00:00:00Z");
    private final Clock clock=Clock.fixed(now,ZoneOffset.UTC);
    private static final Policy OPEN=new Policy(List.of("stub","native-api","remote","engineering"),0,true,3600);

    @Test
    void projectAdoptionRevokesLegacyAccessAtomicallyAndOwnershipCannotBeMoved() throws Exception {
        Path database=temporary.resolve("adoption.db");
        try(var store=new SqliteExecutionStore(database); var execution=new ExecutionService(store,1)) {
            var teams=new TeamService(store,clock); var access=new RemoteAccessService(store,execution,clock);
            Project project=project(store,"legacy"); Team one=teams.create("One",OPEN),two=teams.create("Two",OPEN);
            var pairedInvite=access.createInvitation("Legacy phone",Role.OPERATOR,List.of(project.id()),300,600);
            var device=access.pair(pairedInvite.token());
            var unused=access.createInvitation("Unpaired",Role.VIEWER,List.of(project.id()),300,600);
            sql(database,"CREATE TRIGGER reject_team_audit BEFORE INSERT ON team_audit WHEN NEW.action='PROJECT_ASSIGNED' BEGIN SELECT RAISE(ABORT,'fixture'); END");
            assertThrows(StoreException.class,()->teams.assignProject(one.id(),project.id(),one.revision()));
            assertTrue(teams.projects(one.id()).isEmpty()); assertEquals(1,teams.team(one.id()).revision());
            assertEquals(device.device().id(),access.authenticate(device.credential()).id(),"A failed adoption must not revoke a device independently");
            assertNull(access.invitations(100,0).stream().filter(i->i.id().equals(unused.id())).findFirst().orElseThrow().revokedAt());
            sql(database,"DROP TRIGGER reject_team_audit");
            Change adopted=teams.assignProject(one.id(),project.id(),one.revision());
            assertEquals(2,adopted.revokedInvitations()); assertEquals(1,adopted.revokedDevices());
            assertEquals(401,assertThrows(RemoteAccessException.class,()->access.authenticate(device.credential())).status());
            assertEquals(401,assertThrows(RemoteAccessException.class,()->access.pair(unused.token())).status());
            assertThrows(StoreConflictException.class,()->access.createInvitation("Legacy bypass",Role.VIEWER,List.of(project.id()),300,600));
            assertThrows(StoreConflictException.class,()->teams.assignProject(two.id(),project.id(),two.revision()));
            assertThrows(StoreConflictException.class,()->teams.update(one.id(),1,"Stale",Status.ACTIVE,OPEN));
            assertEquals(2,teams.audit(one.id(),100,0).getFirst().revokedInvitations());
        }
    }

    @Test
    void teamMemberBoundsAndTighteningRevokeCredentialsPermanentlyAcrossRestoreOfPolicy() throws Exception {
        try(var store=new SqliteExecutionStore(temporary.resolve("members.db")); var execution=new ExecutionService(store,1)) {
            var teams=new TeamService(store,clock); var access=new RemoteAccessService(store,execution,clock);
            Project first=project(store,"visible"), hidden=project(store,"other-team"); Team team=teams.create("Team",OPEN), other=teams.create("Other",OPEN);
            teams.assignProject(team.id(),first.id(),team.revision()); teams.assignProject(other.id(),hidden.id(),other.revision());
            assertThrows(StoreConflictException.class,()->teams.createMember(team.id(),teams.team(team.id()).revision(),"Wrong scope",Role.VIEWER,List.of(hidden.id())));
            Member member=teams.createMember(team.id(),teams.team(team.id()).revision(),"Operator",Role.OPERATOR,List.of(first.id()));
            assertThrows(StoreConflictException.class,()->access.createTeamInvitation(member.id(),"Too long",300,3601));
            var invited=access.createTeamInvitation(member.id(),"Phone",300,600); var enrolled=access.pair(invited.token());
            assertEquals(List.of(first.id()),access.authenticate(enrolled.credential()).projectIds());
            assertEquals(404,assertThrows(RemoteAccessException.class,()->access.sessions(enrolled.credential(),hidden.id(),100,0)).status());
            var unpaired=access.createTeamInvitation(member.id(),"Spare phone",300,600);
            Policy viewOnly=new Policy(OPEN.allowedRuntimeIds(),0,false,300);
            Change changed=teams.update(team.id(),teams.team(team.id()).revision(),"Team",Status.ACTIVE,viewOnly);
            assertEquals(2,changed.revokedInvitations()); assertEquals(1,changed.revokedDevices());
            assertEquals(401,assertThrows(RemoteAccessException.class,()->access.authenticate(enrolled.credential())).status());
            teams.update(team.id(),changed.team().revision(),"Team",Status.ACTIVE,OPEN);
            assertEquals(401,assertThrows(RemoteAccessException.class,()->access.pair(unpaired.token())).status());
            assertEquals(401,assertThrows(RemoteAccessException.class,()->access.authenticate(enrolled.credential())).status());
            var fresh=access.pair(access.createTeamInvitation(member.id(),"New device",300,600).token());
            teams.update(team.id(),teams.team(team.id()).revision(),"Team",Status.SUSPENDED,OPEN);
            teams.update(team.id(),teams.team(team.id()).revision(),"Team",Status.ACTIVE,OPEN);
            assertEquals(401,assertThrows(RemoteAccessException.class,()->access.authenticate(fresh.credential())).status());
            var last=access.pair(access.createTeamInvitation(member.id(),"Last device",300,600).token());
            teams.revokeMember(team.id(),member.id(),teams.team(team.id()).revision());
            assertEquals(401,assertThrows(RemoteAccessException.class,()->access.authenticate(last.credential())).status());
            assertThrows(StoreConflictException.class,()->access.createTeamInvitation(member.id(),"Revived",300,600));
        }
    }

    @Test
    void claimQuotaFiltersBeforeLimitAndRetainedPausedGuardConsumesTheSlot() throws Exception {
        try(var store=new SqliteExecutionStore(temporary.resolve("quota.db"))) {
            var teams=new TeamService(store,clock); Policy limited=new Policy(List.of("stub"),1,false,600);
            Team first=teams.create("Limited",limited),second=teams.create("Independent",limited);
            Project a=project(store,"first"),b=project(store,"second"),c=project(store,"independent");
            teams.assignProject(first.id(),a.id(),teams.team(first.id()).revision()); teams.assignProject(first.id(),b.id(),teams.team(first.id()).revision());
            teams.assignProject(second.id(),c.id(),teams.team(second.id()).revision());
            ManagedRun active=run(store,session(store,a,"stub"),0),waiting=run(store,session(store,b,"stub"),1),independent=run(store,session(store,c,"stub"),2);
            store.claimRun(active.run().id(),a.workspace().toString(),now.plusSeconds(3));
            assertEquals(List.of(independent),store.queuedRuns(1),"A limited older team must not consume LIMIT before eligible teams");
            assertThrows(StoreConflictException.class,()->store.claimRun(waiting.run().id(),b.workspace().toString(),now.plusSeconds(4)));
            assertThrows(StoreConflictException.class,()->store.append(waiting.run().id(),UUID.randomUUID(),"fixture",EventType.STATE_CHANGED,
                    new EventPayload.StateChanged(RunState.QUEUED,RunState.RUNNING),RunState.QUEUED,RunState.RUNNING,now.plusSeconds(4)),
                    "The lower-level state-event API must not bypass atomic team claim policy");
            store.pauseRun(active.run().id(),"Unconfirmed owned process",now.plusSeconds(5));
            assertTrue(store.findWorkspaceGuard(a.id()).isPresent());
            assertEquals(List.of(independent),store.queuedRuns(1));
            assertThrows(StoreConflictException.class,()->store.claimRun(waiting.run().id(),b.workspace().toString(),now.plusSeconds(6)));
            store.reconcileWorkspaceGuard(a.id(),active.run().id());
            assertEquals(List.of(waiting),store.queuedRuns(1));
            Team current=teams.team(first.id()); teams.update(first.id(),current.revision(),current.name(),Status.SUSPENDED,limited);
            assertEquals(List.of(independent),store.queuedRuns(1));
            assertThrows(StoreConflictException.class,()->store.createRun(new ManagedRun(Run.queued(UUID.randomUUID(),waiting.run().sessionId(),now.plusSeconds(7)),"denied","normal",null)));
            assertEquals(RunState.QUEUED,store.findRun(waiting.run().id()).orElseThrow().run().state());
        }
    }

    @Test
    void competingClaimsCannotBothConsumeTheLastTeamSlot() throws Exception {
        try(var store=new SqliteExecutionStore(temporary.resolve("race.db"))) {
            var teams=new TeamService(store,clock); Team team=teams.create("Race",new Policy(List.of("stub"),1,false,600));
            Project a=project(store,"a"),b=project(store,"b");
            teams.assignProject(team.id(),a.id(),teams.team(team.id()).revision()); teams.assignProject(team.id(),b.id(),teams.team(team.id()).revision());
            ManagedRun first=run(store,session(store,a,"stub"),0),second=run(store,session(store,b,"stub"),0);
            CountDownLatch start=new CountDownLatch(1);
            try(var threads=Executors.newFixedThreadPool(2)) {
                var x=threads.submit(()->claim(store,first,start)); var y=threads.submit(()->claim(store,second,start)); start.countDown();
                assertEquals(1,(x.get(5,TimeUnit.SECONDS)?1:0)+(y.get(5,TimeUnit.SECONDS)?1:0));
            }
            assertEquals(1,store.listRuns(null,100,0).stream().filter(r->r.run().state()==RunState.RUNNING).count());
            assertEquals(1,store.listRuns(null,100,0).stream().filter(r->r.run().state()==RunState.QUEUED).count());
        }
    }

    @Test
    void usageFreezesAdmissionCohortAndCountsUniqueIncrementalEventsWithoutInventingMissingTokens() throws Exception {
        Path database=temporary.resolve("usage.db"); UUID teamId; UUID firstId; long frozen;
        try(var store=new SqliteExecutionStore(database)) {
            var teams=new TeamService(store,clock); Project project=project(store,"usage"); Session session=session(store,project,"stub");
            ManagedRun historical=run(store,session,-10); store.cancelRun(historical.run().id(),now.minusSeconds(9));
            Team team=teams.create("Usage",OPEN); teamId=team.id(); teams.assignProject(teamId,project.id(),team.revision()); frozen=teams.team(teamId).revision();
            var request=IdempotencyRequest.of("start",session.id(),"same-request","private prompt","normal");
            ManagedRun first=new ManagedRun(Run.queued(UUID.randomUUID(),session.id(),now),"private prompt","normal",null); firstId=first.run().id();
            assertEquals(first,store.createRun(first,request)); assertEquals(first,store.createRun(first,request));
            store.claimRun(firstId,null,now.plusSeconds(1)); UUID event=UUID.randomUUID();
            var initial=new EventPayload.ModelUsage(1,2,3,5,1005);
            store.append(firstId,event,"fixture",EventType.MODEL_USAGE,initial,RunState.RUNNING,RunState.RUNNING,now.plusSeconds(2));
            store.append(firstId,event,"fixture",EventType.MODEL_USAGE,initial,RunState.RUNNING,RunState.RUNNING,now.plusSeconds(3));
            store.append(firstId,UUID.randomUUID(),"fixture",EventType.MODEL_USAGE,new EventPayload.ModelUsage(2,7,11,18,1023),RunState.RUNNING,RunState.RUNNING,now.plusSeconds(4));
            store.append(firstId,UUID.randomUUID(),"fixture",EventType.RUN_FINISHED,new EventPayload.RunFinished(RunState.SUCCEEDED,"checked"),RunState.RUNNING,RunState.SUCCEEDED,now.plusSeconds(5));
            run(store,session,10); run(store,session,20);
            Team before=teams.team(teamId); teams.update(teamId,before.revision(),"Renamed",Status.ACTIVE,OPEN);
            UsageReport report=teams.usage(teamId,now,now.plusSeconds(20),1,0);
            assertEquals(2,report.runCount()); assertEquals(1,report.reportedRunCount()); assertEquals(1,report.notReportedRunCount());
            assertEquals(UsageStatus.PARTIAL,report.tokenStatus()); assertEquals(9L,report.promptTokens()); assertEquals(14L,report.completionTokens()); assertEquals(23L,report.totalTokens());
            assertEquals(1,report.rows().size()); assertEquals(frozen,report.rows().getFirst().policyRevision()); assertEquals(2,report.rows().getFirst().usageEventCount());
            UsageRow missing=teams.usage(teamId,now,now.plusSeconds(20),1,1).rows().getFirst();
            assertEquals(UsageStatus.NOT_REPORTED,missing.tokenStatus()); assertNull(missing.totalTokens());
            assertFalse(report.toString().contains("private prompt")); assertFalse(report.toString().contains(project.workspace().toString()));
        }
        try(var store=new SqliteExecutionStore(database)) {
            UsageReport report=new TeamService(store,clock).usage(teamId,now,now.plusSeconds(20),100,0);
            assertEquals(23L,report.totalTokens()); assertEquals(2,report.runCount()); assertEquals(firstId,report.rows().getFirst().runId()); assertEquals(frozen,report.rows().getFirst().policyRevision());
        }
    }

    @Test
    void managedWorktreeInheritanceAndGraphAdmissionCannotBypassTeamRuntimePolicy() throws Exception {
        try(var store=new SqliteExecutionStore(temporary.resolve("graph.db"))) {
            var teams=new TeamService(store,clock); Project parent=project(store,"parent"); Team team=teams.create("Parent team",OPEN);
            teams.assignProject(team.id(),parent.id(),team.revision());
            Project child=new Project(UUID.randomUUID(),"child",Files.createDirectory(temporary.resolve("child")),now);
            Session session=new Session(UUID.randomUUID(),child.id(),"native-api",now);
            ManagedWorktree tree=new ManagedWorktree(UUID.randomUUID(),parent.id(),child.id(),session.id(),child.workspace().toString(),"fixture-child","a".repeat(40),parent.workspace().toString(),ManagedWorktree.State.CREATING,null,now,now);
            store.createManagedWorktree(tree,child,session); store.transitionManagedWorktree(tree.id(),ManagedWorktree.State.CREATING,ManagedWorktree.State.READY,null,now);
            store.saveWorkspaceAuthorization(new WorkspaceAuthorization(child.id(),child.workspace().toString(),true,now));
            assertEquals(2,teams.projects(team.id()).size());
            Team current=teams.team(team.id()); teams.update(team.id(),current.revision(),current.name(),Status.ACTIVE,new Policy(List.of("stub"),0,false,600));
            ManagedRun attempt=new ManagedRun(Run.queued(UUID.randomUUID(),session.id(),now),"graph fixture","normal",null);
            WorkflowNode node=new WorkflowNode("one",session.id(),child.id(),attempt.run().id(),List.of(),child.workspace().toString(),tree.branch(),tree.baseCommit(),RunState.QUEUED,"native-api");
            Workflow graph=new Workflow(UUID.randomUUID(),parent.id(),"Graph",1,Workflow.State.RUNNING,List.of(node),now,now,null);
            assertThrows(StoreConflictException.class,()->store.createWorkflow(graph,List.of(attempt),"graph","b".repeat(64)));
            assertTrue(store.listWorkflows(parent.id(),100,0).isEmpty()); assertTrue(store.listRuns(null,100,0).isEmpty());
            assertThrows(StoreConflictException.class,()->store.createRun(attempt));
            Team other=teams.create("Other",OPEN); assertThrows(StoreConflictException.class,()->teams.assignProject(other.id(),child.id(),other.revision()));
        }
    }

    @Test
    void sameTeamRemoteBindingIsRequiredButSuspensionDoesNotDiscardAnExistingLease() throws Exception {
        try(var store=new SqliteExecutionStore(temporary.resolve("remote.db"))) {
            var teams=new TeamService(store,clock); Team first=teams.create("First",OPEN),second=teams.create("Second",OPEN);
            Project a=project(store,"remote-a"),b=project(store,"remote-b");
            teams.assignProject(first.id(),a.id(),first.revision()); teams.assignProject(second.id(),b.id(),second.revision());
            var coordinator=new RemoteCoordinator(store,store,Duration.ofSeconds(30)); var enrollment=coordinator.createEnrollment("Owned Worker",300);
            String credential=RemoteCoordinator.newSecret(); var worker=coordinator.enroll(enrollment.token(),credential); UUID boot=UUID.randomUUID();
            coordinator.hello(credential,boot,List.of(new RemoteProtocol.Workspace("fixture",temporary.resolve("remote-files").toString(),List.of("stub"))));
            teams.assignWorker(first.id(),worker.id(),teams.team(first.id()).revision());
            assertThrows(StoreConflictException.class,()->coordinator.bind(b.id(),worker.id(),"fixture","stub"));
            coordinator.bind(a.id(),worker.id(),"fixture","stub");
            Session session=session(store,a,"remote"); ManagedRun attempt=run(store,session,0); store.claimRun(attempt.run().id(),a.workspace().toString(),now.plusSeconds(1));
            var lease=store.createRemoteLease(attempt.run().id(),a.id(),attempt.prompt(),Instant.now(),Duration.ofSeconds(30)).orElseThrow();
            assertNotNull(coordinator.poll(credential,boot).lease());
            Team current=teams.team(first.id()); teams.update(first.id(),current.revision(),current.name(),Status.SUSPENDED,OPEN);
            assertEquals(RemoteProtocol.LeaseState.ACTIVE,coordinator.heartbeat(credential,boot,lease.id(),lease.generation()).state());
            coordinator.frame(credential,boot,lease.id(),lease.generation(),RemoteProtocol.Frame.finished(1,RunState.SUCCEEDED,"cleanup confirmed",true));
            assertEquals(RemoteProtocol.LeaseState.FINISHED,store.findRemoteLease(lease.id()).orElseThrow().state());
            assertThrows(StoreConflictException.class,()->store.createRun(new ManagedRun(Run.queued(UUID.randomUUID(),session.id(),now.plusSeconds(2)),"no new lease","normal",null)));
            assertTrue(store.findWorkspaceGuard(a.id()).isPresent(),"Team suspension does not clear ownership or equate final frame with publication");
        }
    }

    @Test
    void retryContinuationAndEngineeringUseTheSameAdmissionPolicyAndRollbackTheirPartialRows() throws Exception {
        try(var store=new SqliteExecutionStore(temporary.resolve("entry-points.db"))) {
            var teams=new TeamService(store,clock); Project project=project(store,"entry-points"); Team team=teams.create("Policy",OPEN);
            teams.assignProject(team.id(),project.id(),team.revision()); Session session=session(store,project,"native-api");
            ManagedRun original=run(store,session,0); store.claimRun(original.run().id(),null,now.plusSeconds(1));
            store.saveCheckpoint(original.run().id(),new RuntimeCheckpoint("native-fixture","retained context","Reviewed context"),now.plusSeconds(2));
            store.pauseRun(original.run().id(),"Checkpoint boundary",now.plusSeconds(3));
            var checkpoint=store.findCheckpoint(original.run().id()).orElseThrow();
            Team before=teams.team(team.id()); teams.update(team.id(),before.revision(),before.name(),Status.ACTIVE,new Policy(List.of("stub"),0,false,600));
            ManagedRun child=new ManagedRun(Run.queued(UUID.randomUUID(),session.id(),now.plusSeconds(4)),original.prompt(),original.scenario(),original.run().id());
            var resumeKey=IdempotencyRequest.of("resume",original.run().id(),"resume-once");
            assertTrue(assertThrows(StoreConflictException.class,()->store.createRun(child)).getMessage().contains("Team policy"));
            assertTrue(assertThrows(StoreConflictException.class,()->store.createResumedRun(child,original.run().id(),checkpoint.revision(),checkpoint.sha256(),resumeKey)).getMessage().contains("Team policy"));
            assertTrue(store.resumedRunId(original.run().id()).isEmpty()); assertTrue(store.findRun(child.run().id()).isEmpty());
            assertTrue(assertThrows(StoreConflictException.class,()->engineering(store,project)).getMessage().contains("Team policy"));
            assertEquals(1,store.listSessions(project.id(),100,0).size(),"Denied engineering admission rolls back its dedicated session");
            assertEquals(1,store.listRuns(null,100,0).size());
            before=teams.team(team.id()); teams.update(team.id(),before.revision(),before.name(),Status.ACTIVE,OPEN);
            assertEquals(child,store.createResumedRun(child,original.run().id(),checkpoint.revision(),checkpoint.sha256(),resumeKey));
            assertEquals(child,store.createResumedRun(child,original.run().id(),checkpoint.revision(),checkpoint.sha256(),resumeKey));
            assertEquals(2,teams.usage(team.id(),now,now.plusSeconds(10),100,0).runCount(),"A continuation is one new admission, including idempotent response recovery");
            store.cancelRun(child.run().id(),now.plusSeconds(5));
            assertNotNull(engineering(store,project));
            assertEquals(3,teams.usage(team.id(),now,now.plusSeconds(10),100,0).runCount());
        }
    }

    @Test
    void aWorkerCannotTakeAnUnclaimedOfferAfterTheTeamIsSuspended() throws Exception {
        try(var store=new SqliteExecutionStore(temporary.resolve("offered.db"))) {
            var teams=new TeamService(store,clock); Team team=teams.create("Offered",OPEN); Project project=project(store,"offered-project");
            teams.assignProject(team.id(),project.id(),team.revision());
            var coordinator=new RemoteCoordinator(store,store,Duration.ofSeconds(30)); var enrollment=coordinator.createEnrollment("Pending Worker",300);
            String credential=RemoteCoordinator.newSecret(); var worker=coordinator.enroll(enrollment.token(),credential); UUID boot=UUID.randomUUID();
            coordinator.hello(credential,boot,List.of(new RemoteProtocol.Workspace("fixture",temporary.resolve("offered-files").toString(),List.of("stub"))));
            teams.assignWorker(team.id(),worker.id(),teams.team(team.id()).revision()); coordinator.bind(project.id(),worker.id(),"fixture","stub");
            ManagedRun run=run(store,session(store,project,"remote"),0); store.claimRun(run.run().id(),project.workspace().toString(),now.plusSeconds(1));
            var lease=store.createRemoteLease(run.run().id(),project.id(),run.prompt(),Instant.now(),Duration.ofSeconds(30)).orElseThrow();
            Team current=teams.team(team.id()); teams.update(team.id(),current.revision(),current.name(),Status.SUSPENDED,OPEN);
            assertNull(coordinator.poll(credential,boot).lease());
            assertEquals(RemoteProtocol.LeaseState.OFFERED,store.findRemoteLease(lease.id()).orElseThrow().state());
            assertEquals(lease.expiresAt(),store.findRemoteLease(lease.id()).orElseThrow().expiresAt(),"A denied delivery cannot extend the lease");
            assertTrue(store.findWorkspaceGuard(project.id()).isPresent());
            current=teams.team(team.id()); teams.update(team.id(),current.revision(),current.name(),Status.ACTIVE,OPEN);
            assertEquals(lease.id(),coordinator.poll(credential,boot).lease().id(),"An explicit policy restoration may release the original, still-live offer, never a replacement lease");
        }
    }

    @Test
    void exactSchemaEightUpgradeRetainsHistoryAndCreatesNonExecutablePreMigrationSnapshot() throws Exception {
        Path database=temporary.resolve("v8.db"); UUID projectId=UUID.randomUUID();
        seedV8(database,projectId);
        try(var store=new SqliteExecutionStore(database)) {
            assertEquals(12, store.schemaVersion()); assertEquals("Before teams",store.findProject(projectId).orElseThrow().name());
            var backup=store.upgradeBackup().orElseThrow(); assertEquals(8,backup.schemaVersion());
            assertEquals(8,StorageMaintenance.inspect(Path.of(backup.file())).schemaVersion());
            assertTrue(StorageMaintenance.inspect(Path.of(backup.file())).recoveryQuarantined());
            assertTrue(new TeamService(store,clock).teams(100,0).isEmpty());
        }
        try(var reopened=new SqliteExecutionStore(database)) { assertTrue(reopened.upgradeBackup().isEmpty()); assertEquals("Before teams",reopened.findProject(projectId).orElseThrow().name()); }
    }

    private Project project(SqliteExecutionStore store,String name) throws Exception {
        Project project=store.createProject(new Project(UUID.randomUUID(),name,Files.createDirectory(temporary.resolve(name)),now.minusSeconds(100)));
        store.saveWorkspaceAuthorization(new WorkspaceAuthorization(project.id(),project.workspace().toString(),true,now.minusSeconds(99))); return project;
    }
    private Session session(SqliteExecutionStore store,Project project,String runtime) { return store.createSession(new Session(UUID.randomUUID(),project.id(),runtime,now.minusSeconds(50))); }
    private ManagedRun run(SqliteExecutionStore store,Session session,int seconds) { return store.createRun(new ManagedRun(Run.queued(UUID.randomUUID(),session.id(),now.plusSeconds(seconds)),"fixture task","normal",null)); }
    private boolean claim(SqliteExecutionStore store,ManagedRun run,CountDownLatch start) throws Exception { start.await(); try { store.claimRun(run.run().id(),null,now.plusSeconds(1)); return true; } catch(StoreConflictException expected) { return false; } }
    private EngineeringProtocol.Execution engineering(SqliteExecutionStore store,Project project) {
        UUID id=UUID.randomUUID(); Session session=new Session(UUID.randomUUID(),project.id(),"engineering",now);
        ManagedRun run=new ManagedRun(Run.queued(UUID.randomUUID(),session.id(),now),"engineering:"+id,"normal",null);
        var snapshot=new EngineeringProtocol.PlanSnapshot("fixture",EngineeringProtocol.Kind.PIPELINE,project.workspace().toString(),"a".repeat(64),"b".repeat(40),"c".repeat(64),"immutable-fixture-plan");
        var execution=new EngineeringProtocol.Execution(id,project.id(),session.id(),run.run().id(),"fixture","Team engineering policy",EngineeringProtocol.Kind.PIPELINE,null,null,snapshot,RunState.QUEUED,EngineeringProtocol.ExecutionState.QUEUED,null,null,null,now);
        return store.createEngineeringExecution(execution,session,run,null,"a".repeat(64));
    }
    private static void sql(Path database,String statement) throws Exception { try(var db=DriverManager.getConnection("jdbc:sqlite:"+database.toUri());var s=db.createStatement()) { s.execute(statement); } }
    private void seedV8(Path database,UUID projectId) throws Exception {
        List<String> names=List.of("V001__execution_store.sql","V002__workspace_execution.sql","V003__managed_worktrees.sql","V004__native_checkpoints.sql","V005__workflows.sql","V006__remote_workers.sql","V007__remote_access.sql","V008__engineering.sql");
        try(var db=DriverManager.getConnection("jdbc:sqlite:"+database.toUri());var statement=db.createStatement()) {
            statement.execute("CREATE TABLE schema_migrations(version INTEGER PRIMARY KEY,name TEXT NOT NULL,checksum TEXT NOT NULL,applied_at TEXT NOT NULL)");
            int version=0;
            for(String name:names) {
                byte[] bytes; try(var input=SchemaMigrator.class.getResourceAsStream("/db/migration/"+name)) { bytes=input.readAllBytes(); }
                for(String sql:new String(bytes,StandardCharsets.UTF_8).split(";")) if(!sql.isBlank()) statement.execute(sql);
                try(var insert=db.prepareStatement("INSERT INTO schema_migrations VALUES(?,?,?,?)")) { insert.setInt(1,++version); insert.setString(2,name); insert.setString(3,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))); insert.setString(4,now.toString()); insert.executeUpdate(); }
            }
            statement.execute("PRAGMA user_version=8");
            try(var insert=db.prepareStatement("INSERT INTO projects VALUES(?,?,?,?)")) { insert.setString(1,projectId.toString()); insert.setString(2,"Before teams"); insert.setString(3,temporary.toString()); insert.setString(4,now.toString()); insert.executeUpdate(); }
        }
    }
}
