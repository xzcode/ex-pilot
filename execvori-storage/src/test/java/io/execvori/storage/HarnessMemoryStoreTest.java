package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;
import static io.execvori.control.harness.HarnessMemory.*;
import io.execvori.control.ExecutionService;
import io.execvori.control.harness.HarnessMemory;
import io.execvori.control.store.IdempotencyRequest;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.control.teams.TeamProtocol;
import io.execvori.control.teams.TeamService;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RuntimeCheckpoint;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(25)
class HarnessMemoryStoreTest {
    @TempDir Path directory;

    @Test
    void projectScopedCrudUsesCasAndPaginationAndSurvivesRestart() throws Exception {
        Path database = directory.resolve("memory.db"); UUID projectId, memoryId;
        try (var store = new SqliteExecutionStore(database)) {
            Project project = project(store,"One"), other = project(store,"Two"); projectId = project.id();
            Session owner = session(store, project, "stub"), foreign = session(store, other, "stub");
            assertEquals(0, store.projectMemories(project.id(),100,0).revision());
            Memory first = store.createProjectMemory(project.id(),0,"  First  ","Persistent note",Instant.now()).entry();
            memoryId = first.id(); assertEquals("First",first.title());
            assertThrows(StoreConflictException.class, () -> store.createProjectMemory(project.id(),0,"Stale","No",Instant.now()));
            assertThrows(StoreNotFoundException.class, () -> store.previewHarnessContext(foreign.id(),"Task",List.of(first.id())));
            assertThrows(StoreNotFoundException.class, () -> store.updateProjectMemory(other.id(),first.id(),0,"Foreign","No",Instant.now()));
            assertEquals(0,store.projectMemories(other.id(),100,0).revision());
            store.createProjectMemory(project.id(),1,"Second","Second note",Instant.now());
            assertEquals(2,store.projectMemories(project.id(),1,0).total());
            assertEquals(1,store.projectMemories(project.id(),1,1).entries().size());
            assertEquals(0,store.projectMemories(project.id(),1,2).entries().size());
            assertEquals(2,store.projectMemories(project.id(),100,0).revision());
            assertThrows(StoreConflictException.class, () -> store.deleteProjectMemory(project.id(), first.id(),1,Instant.now()));
            assertEquals("Persistent note",store.previewHarnessContext(owner.id(),"Task",List.of(first.id())).memories().getFirst().content());
        }
        try(var reopened=new SqliteExecutionStore(database)) {
            var catalog=reopened.projectMemories(projectId,100,0);
            assertEquals(2,catalog.revision()); assertEquals(2,catalog.total());
            assertTrue(catalog.entries().stream().anyMatch(m -> m.id().equals(memoryId) && m.content().equals("Persistent note")));
        }
    }

    @Test
    void twoConcurrentEditsAtOneRevisionPublishExactlyOnce() throws Exception {
        try (var store = new SqliteExecutionStore(directory.resolve("cas.db")); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var project=project(store,"CAS"); var memory=store.createProjectMemory(project.id(),0,"Original","Original",Instant.now()).entry();
            var a=executor.submit(() -> edit(store,project.id(),memory.id(),"A"));
            var b=executor.submit(() -> edit(store,project.id(),memory.id(),"B"));
            assertEquals(1,(a.get()?1:0)+(b.get()?1:0));
            assertEquals(2,store.projectMemories(project.id(),100,0).revision());
        }
    }

    @Test
    void changedSelectionRollsBackRunAndReceiptBeforeAdmission() throws Exception {
        try(var store=new SqliteExecutionStore(directory.resolve("stale.db"))) {
            var project=project(store,"Stale"); var owner=session(store,project,"stub");
            var memory=store.createProjectMemory(project.id(),0,"Note","Old value",Instant.now()).entry();
            var reviewed=store.previewHarnessContext(owner.id(),"Task",List.of(memory.id()));
            var queued=new ManagedRun(Run.queued(UUID.randomUUID(),owner.id(),Instant.now()),reviewed.composedPrompt(),"normal",null);
            var key=request(owner.id(),"stale",reviewed);
            store.updateProjectMemory(project.id(),memory.id(),1,"Note","New value",Instant.now());
            assertThrows(StoreConflictException.class, () -> store.createHarnessRun(queued,reviewed,key));
            assertTrue(store.findRun(queued.run().id()).isEmpty());
            assertTrue(store.findIdempotentRun(key).isEmpty());
            assertTrue(store.listRuns(owner.id(),100,0).isEmpty());
        }
    }

    @Test
    void frozenContextAndIdempotencySurviveDeletionRetryAndActualReopen() throws Exception {
        Path database=directory.resolve("frozen.db"); UUID runId, sessionId; ContextReview reviewed; UUID memoryId;
        try(var store=new SqliteExecutionStore(database); var service=new ExecutionService(store,1)) {
            var project=service.createProject("Frozen",directory.toString());
            var owner=service.createSession(project.id(),"stub"); sessionId=owner.id();
            var memory=service.createProjectMemory(project.id(),0,"Architecture","Original reviewed note").entry();memoryId=memory.id();
            reviewed=service.harnessContextPreview(owner.id(),"Perform this task",List.of(memory.id()));
            var result=service.startHarnessRun(owner.id(),reviewed.prompt(),List.of(memory.id()),reviewed.memoryRevision(),reviewed.contextSha256(),"once");
            runId=result.run().run().id(); await(service,runId);
            service.updateProjectMemory(project.id(),memory.id(),1,"Architecture","Later value");
            service.deleteProjectMemory(project.id(),memory.id(),2);
            var replay=service.startHarnessRun(owner.id(),reviewed.prompt(),List.of(memory.id()),1,reviewed.contextSha256(),"once");
            assertEquals(runId,replay.run().run().id());
            assertEquals("Original reviewed note",replay.context().memories().getFirst().content());
            assertThrows(StoreConflictException.class, () -> service.startHarnessRun(owner.id(),"Changed task",List.of(memory.id()),1,reviewed.contextSha256(),"once"));
            var retry=service.retry(runId,"retry"); await(service,retry.run().id());
            assertEquals(reviewed.composedPrompt(),retry.prompt());
            assertEquals(reviewed.contextSha256(),service.harnessRunContext(retry.run().id()).contextSha256());
            assertEquals("Original reviewed note",service.harnessRunContext(retry.run().id()).memories().getFirst().content());
            var ordinary=service.startRun(owner.id(),"Ordinary input", "normal"); await(service,ordinary.run().id());
            assertEquals("Ordinary input",ordinary.prompt());
            assertThrows(StoreNotFoundException.class, () -> service.harnessRunContext(ordinary.run().id()));
        }
        try(var store=new SqliteExecutionStore(database);var service=new ExecutionService(store,1)) {
            var replay=service.startHarnessRun(sessionId,reviewed.prompt(),List.of(memoryId),1,reviewed.contextSha256(),"once");
            assertEquals(runId,replay.run().run().id());
            assertEquals(reviewed.composedPrompt(),replay.context().composedPrompt());
        }
    }

    @Test
    void teamAdmissionRefusalLeavesNoRunFrozenContextOrIdempotencyReceipt() throws Exception {
        try(var store=new SqliteExecutionStore(directory.resolve("governance.db"));var service=new ExecutionService(store,1)) {
            var project=service.createProject("Governed",directory.toString());var owner=service.createSession(project.id(),"stub");
            var teams=new TeamService(store);
            var team=teams.create("Restricted",new TeamProtocol.Policy(List.of("native-api"),0,false,3600));
            teams.assignProject(team.id(),project.id(),team.revision());
            var reviewed=service.harnessContextPreview(owner.id(),"Task",List.of());
            assertThrows(StoreConflictException.class, () -> service.startHarnessRun(owner.id(),"Task",List.of(),0,reviewed.contextSha256(),"blocked"));
            assertTrue(store.listRuns(owner.id(),100,0).isEmpty());
            assertTrue(store.findIdempotentRun(request(owner.id(),"blocked",reviewed)).isEmpty());
        }
    }

    @Test
    void checkpointContinuationCopiesOriginalMemoryWithoutConsultingDeletedCatalog() throws Exception {
        try(var store=new SqliteExecutionStore(directory.resolve("resume.db"))) {
            var project=project(store,"Resume");var owner=session(store,project,"stub");
            var memory=store.createProjectMemory(project.id(),0,"Pinned","Pinned note",Instant.now()).entry();
            var reviewed=store.previewHarnessContext(owner.id(),"Task",List.of(memory.id()));
            var source=new ManagedRun(Run.queued(UUID.randomUUID(),owner.id(),Instant.now()),reviewed.composedPrompt(),"normal",null);
            store.createHarnessRun(source,reviewed,request(owner.id(),"start",reviewed));
            store.append(source.run().id(),UUID.randomUUID(),"test",EventType.STATE_CHANGED,
                    new EventPayload.StateChanged(RunState.QUEUED,RunState.RUNNING),RunState.QUEUED,RunState.RUNNING,Instant.now());
            store.saveCheckpoint(source.run().id(),new RuntimeCheckpoint("fixture-v1","saved exact runtime image","Safe test checkpoint"),Instant.now());
            store.pauseRun(source.run().id(),"Explicit fixture pause",Instant.now());
            var checkpoint=store.findCheckpoint(source.run().id()).orElseThrow();
            store.deleteProjectMemory(project.id(),memory.id(),1,Instant.now());
            var child=new ManagedRun(Run.queued(UUID.randomUUID(),owner.id(),Instant.now()),source.prompt(),"normal",source.run().id());
            store.createResumedRun(child,source.run().id(),checkpoint.revision(),checkpoint.sha256(),
                    IdempotencyRequest.of("resume",source.run().id(),"resume","true"));
            var frozen=store.findHarnessContext(child.run().id()).orElseThrow();
            assertEquals(reviewed.contextSha256(),frozen.contextSha256());
            assertEquals("Pinned note",frozen.memories().getFirst().content());
        }
    }

    private static boolean edit(SqliteExecutionStore store, UUID project, UUID memory, String value) {
        try { store.updateProjectMemory(project,memory,1,"Edited",value,Instant.now()); return true; }
        catch(StoreConflictException conflict) { return false; }
    }
    private Project project(SqliteExecutionStore store,String name) {
        return store.createProject(new Project(UUID.randomUUID(),name,directory.resolve(name),Instant.now()));
    }
    private static Session session(SqliteExecutionStore store,Project project,String runtime) {
        return store.createSession(new Session(UUID.randomUUID(),project.id(),runtime,Instant.now()));
    }
    private static IdempotencyRequest request(UUID session,String key,ContextReview review) {
        return IdempotencyRequest.of(HarnessMemory.IDEMPOTENT_OPERATION,session,key,review.prompt(),
                HarnessMemory.selectedIds(review.memories().stream().map(Memory::id).toList()).toString(),
                Long.toString(review.memoryRevision()),review.contextSha256());
    }
    private static void await(ExecutionService service,UUID id) throws Exception {
        long until=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while(System.nanoTime()<until) {
            if(service.run(id).run().state().isTerminal() && !service.executionActive(id)) {
                assertEquals(RunState.SUCCEEDED,service.run(id).run().state()); return;
            }
            Thread.sleep(10);
        }
        fail("Fixture run did not complete");
    }
}
