package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.ExecutionService;
import io.execvori.control.WorkspaceAuthorizationException;
import io.execvori.control.WorktreeConflictException;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.ManagedWorktree;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.AgentRuntime;
import io.execvori.runtime.spi.RuntimeCapability;
import io.execvori.runtime.spi.RuntimeDescriptor;
import io.execvori.runtime.spi.RuntimeSession;
import io.execvori.runtime.spi.SessionRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Uses real Git and SQLite. No model, provider credentials or private repository is involved. */
@Timeout(60)
class ManagedWorktreeLifecycleTest {
    @TempDir Path temporary;

    @Test
    void createsIsolatedCheckoutAndBoundSessionThenRemovesOnlyCheckoutAndRetainsHistoryAndBranch() throws Exception {
        Path root = repository();
        Path destination = root.getParent().resolve("feature checkout 中文");
        Path database = temporary.resolve("lifecycle.db");
        ManagedWorktree worktree;
        UUID parentId;
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 1)) {
            Project parent = service.createProject("Source", root.toString());
            parentId = parent.id();
            assertThrows(WorkspaceAuthorizationException.class, () -> create(service, parent, destination, "feature/session"));
            authorize(service, parent);
            worktree = create(service, parent, destination, "feature/session");
            assertEquals(ManagedWorktree.State.READY, worktree.state());
            assertEquals(destination.toString(), service.project(worktree.projectId()).workspace().toString());
            assertEquals(worktree.projectId(), service.session(worktree.sessionId()).projectId());
            assertEquals("stub", service.session(worktree.sessionId()).runtimeId());
            assertFalse(service.workspaceAuthorization(worktree.projectId()).authorized());
            assertEquals("seed\n", Files.readString(destination.resolve("source.txt")));
            Files.writeString(destination.resolve("source.txt"), "feature change\n");
            assertEquals("seed\n", Files.readString(root.resolve("source.txt")), "Linked checkout must not modify the source checkout");
            assertThrows(WorktreeConflictException.class, () -> service.removeManagedWorktree(parent.id(), worktreeId(service, parent.id()), destination.toString()));
            git(destination, "add", "source.txt");
            git(destination, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "commit", "-m", "retained work");
            service.authorizeWorkspace(worktree.projectId(), destination.toString(), true);
        }
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 1)) {
            ManagedWorktree persisted = service.managedWorktrees(parentId, 100, 0).getFirst();
            assertEquals(worktree, persisted);
            assertTrue(service.workspaceAuthorization(worktree.projectId()).authorized());
            assertThrows(IllegalArgumentException.class, () -> service.removeManagedWorktree(parentId, worktree.id(), root.toString()));
            Project unrelated = service.createProject("Other", root.toString());
            assertThrows(WorkspaceAuthorizationException.class, () -> service.removeManagedWorktree(unrelated.id(), worktree.id(), destination.toString()));
            ManagedWorktree removed = service.removeManagedWorktree(parentId, worktree.id(), destination.toString());
            assertEquals(ManagedWorktree.State.REMOVED, removed.state());
            assertFalse(Files.exists(destination));
            assertFalse(service.workspaceAuthorization(worktree.projectId()).authorized());
            assertEquals(worktree.sessionId(), service.session(worktree.sessionId()).id());
            assertEquals("retained work", git(root, "log", "-1", "--format=%s", worktree.branch()).strip());
            assertThrows(WorktreeConflictException.class, () -> service.createSession(worktree.projectId(), "stub"));
            assertThrows(WorktreeConflictException.class, () -> service.startRun(worktree.sessionId(), "not a ready worktree", "normal"));
            assertEquals(removed, service.removeManagedWorktree(parentId, worktree.id(), destination.toString()));
        }
    }

    @Test
    void refusesUntrackedIgnoredAndHiddenIndexChangesWithoutDeletingFiles() throws Exception {
        Path root = repository();
        Path destination = root.getParent().resolve("dirty");
        try (var store = new SqliteExecutionStore(temporary.resolve("dirty.db")); var service = new ExecutionService(store, 1)) {
            Project parent = authorized(service, root);
            ManagedWorktree worktree = create(service, parent, destination, "dirty-branch");
            Files.writeString(destination.resolve("local.txt"), "not committed");
            assertRemovalRefused(service, parent, worktree);
            Files.delete(destination.resolve("local.txt"));
            git(destination, "config", "--local", "core.excludesFile", root.resolve("ignore-file").toString());
            Files.writeString(root.resolve("ignore-file"), "cache.bin\n");
            Files.writeString(destination.resolve("cache.bin"), "ignored but valuable");
            assertRemovalRefused(service, parent, worktree);
            Files.delete(destination.resolve("cache.bin"));
            git(destination, "update-index", "--assume-unchanged", "source.txt");
            Files.writeString(destination.resolve("source.txt"), "hidden edit\n");
            assertRemovalRefused(service, parent, worktree);
            assertEquals("hidden edit\n", Files.readString(destination.resolve("source.txt")));
            git(destination, "update-index", "--no-assume-unchanged", "source.txt");
            Files.writeString(destination.resolve("source.txt"), "seed\n");
            assertEquals(ManagedWorktree.State.REMOVED, service.removeManagedWorktree(parent.id(), worktree.id(), destination.toString()).state());
        }
    }

    @Test
    void rejectsExistingBranchPathsCheckoutFiltersAndChangedOwnership() throws Exception {
        Path root = repository();
        try (var store = new SqliteExecutionStore(temporary.resolve("conflicts.db")); var service = new ExecutionService(store, 1)) {
            Project parent = authorized(service, root);
            String sourceBranch = git(root, "symbolic-ref", "--short", "HEAD").strip();
            Path target = root.getParent().resolve("conflict");
            assertThrows(WorktreeConflictException.class, () -> create(service, parent, target, sourceBranch));
            assertThrows(WorktreeConflictException.class, () -> create(service, parent, root.resolve("nested"), "nested"));
            Files.createDirectory(target);
            Files.writeString(target.resolve("valuable"), "keep");
            assertThrows(WorktreeConflictException.class, () -> create(service, parent, target, "existing-path"));
            assertEquals("keep", Files.readString(target.resolve("valuable")));
            git(root, "config", "filter.unsafe.smudge", "must-not-run");
            assertThrows(WorktreeConflictException.class, () -> create(service, parent, root.getParent().resolve("filtered"), "filtered"));
            assertTrue(service.managedWorktrees(parent.id(), 100, 0).isEmpty(), "Unsafe checkout is rejected before durable creation");
            git(root, "config", "--unset", "filter.unsafe.smudge");
            Path safe = root.getParent().resolve("owned");
            ManagedWorktree worktree = create(service, parent, safe, "owned");
            git(root, "worktree", "unlock", safe.toString());
            git(root, "worktree", "lock", "--reason", "external owner", safe.toString());
            assertRemovalRefused(service, parent, worktree);
            assertEquals("seed\n", Files.readString(safe.resolve("source.txt")));
        }
    }

    @Test
    void checkoutRefusesActiveHookPoliciesWithoutExecutingThemAndDisablesOptionalFsmonitor() throws Exception {
        Path root = repository();
        Path hookMarker = root.getParent().resolve("hook-was-executed");
        Path hooks = Files.createDirectory(root.getParent().resolve("hooks"));
        Path hook = hooks.resolve("post-checkout");
        Files.writeString(hook, "#!/bin/sh\nprintf executed > '" + hookMarker + "'\n");
        hook.toFile().setExecutable(true);
        git(root, "config", "core.hooksPath", hooks.toString());
        git(root, "config", "core.fsmonitor", hooks.resolve("fsmonitor").toString());
        try (var store = new SqliteExecutionStore(temporary.resolve("hooks.db")); var service = new ExecutionService(store, 1)) {
            Project parent = authorized(service, root);
            assertThrows(WorktreeConflictException.class,
                    () -> create(service, parent, root.getParent().resolve("no-hooks"), "no-hooks"));
            assertTrue(service.managedWorktrees(parent.id(), 100, 0).isEmpty());
            assertFalse(Files.exists(hookMarker));
            Files.delete(hook);
            ManagedWorktree worktree = create(service, parent, root.getParent().resolve("no-hooks"), "no-hooks");
            assertEquals(ManagedWorktree.State.READY, worktree.state());
            assertFalse(Files.exists(hookMarker));
            assertEquals(hooks.toString(), git(root, "config", "core.hooksPath").strip(), "Stored Git configuration stays intact");
        }
    }

    @Test
    void restartRequiresExplicitReconciliationAndNeverRestoresExecutionGrant() throws Exception {
        Path root = repository();
        Path destination = root.getParent().resolve("recovered");
        Path database = temporary.resolve("recovery.db");
        ManagedWorktree worktree;
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 1)) {
            Project parent = authorized(service, root);
            worktree = create(service, parent, destination, "recovered");
            service.authorizeWorkspace(worktree.projectId(), destination.toString(), true);
            // Simulate interruption after intent was stored and before Git remove completed.
            store.transitionManagedWorktree(worktree.id(), ManagedWorktree.State.READY, ManagedWorktree.State.REMOVING, null, Instant.now());
            git(root, "worktree", "unlock", destination.toString());
        }
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 1)) {
            assertEquals(ManagedWorktree.State.RECOVERY_REQUIRED, service.managedWorktrees(worktree.parentProjectId(), 10, 0).getFirst().state());
            assertFalse(service.workspaceAuthorization(worktree.projectId()).authorized());
            assertThrows(WorktreeConflictException.class, () -> service.authorizeWorkspace(worktree.projectId(), destination.toString(), true));
            assertThrows(WorktreeConflictException.class, () -> service.startRun(worktree.sessionId(), "premature", "normal"));
            assertThrows(IllegalArgumentException.class, () -> service.reconcileManagedWorktree(worktree.parentProjectId(), worktree.id(), destination.toString(), false));
            assertEquals(ManagedWorktree.State.READY, service.reconcileManagedWorktree(worktree.parentProjectId(), worktree.id(), destination.toString(), true).state());
            assertFalse(service.workspaceAuthorization(worktree.projectId()).authorized());
            store.transitionManagedWorktree(worktree.id(), ManagedWorktree.State.READY, ManagedWorktree.State.REMOVING, null, Instant.now());
            git(root, "worktree", "unlock", destination.toString());
            git(root, "worktree", "remove", destination.toString());
        }
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 1)) {
            assertEquals(ManagedWorktree.State.REMOVED, service.reconcileManagedWorktree(worktree.parentProjectId(), worktree.id(), destination.toString(), true).state());
            assertFalse(Files.exists(destination));
            assertEquals(worktree.sessionId(), service.session(worktree.sessionId()).id());
        }
    }

    @Test
    void retainedExecutionGuardAndPausedRunPreventRemovalUntilBothAreResolved() throws Exception {
        Path root = repository();
        Path destination = root.getParent().resolve("guarded");
        Path database = temporary.resolve("guarded.db");
        ManagedWorktree worktree;
        UUID runId = UUID.randomUUID();
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 1, List.of(new NeverStartedRuntime()))) {
            Project parent = authorized(service, root);
            worktree = service.createManagedWorktree(parent.id(), "Guarded", destination.toString(), "guarded", "HEAD", "external-fixture");
            service.authorizeWorkspace(worktree.projectId(), destination.toString(), true);
        }
        try (var store = new SqliteExecutionStore(database)) {
            Instant now = Instant.now();
            store.createRun(new ManagedRun(Run.queued(runId, worktree.sessionId(), now), "interrupted fixture", "normal", null));
            store.claimRun(runId, destination.toString(), now);
        }
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 1, List.of(new NeverStartedRuntime()))) {
            assertEquals(RunState.PAUSED, service.run(runId).run().state());
            assertThrows(WorktreeConflictException.class, () -> service.removeManagedWorktree(worktree.parentProjectId(), worktree.id(), destination.toString()));
            service.reconcileWorkspace(worktree.projectId(), runId, true);
            assertThrows(WorktreeConflictException.class, () -> service.removeManagedWorktree(worktree.parentProjectId(), worktree.id(), destination.toString()));
            service.cancel(runId);
            assertEquals(ManagedWorktree.State.REMOVED, service.removeManagedWorktree(worktree.parentProjectId(), worktree.id(), destination.toString()).state());
        }
    }

    @Test
    void concurrentRevocationAndCreationHaveOneAuthorizedOrderingAndRemovalRevokesAnyRacingGrant() throws Exception {
        Path root = repository();
        Path destination = root.getParent().resolve("racing");
        try (var store = new SqliteExecutionStore(temporary.resolve("race.db")); var service = new ExecutionService(store, 1);
             var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Project parent = authorized(service, root);
            CountDownLatch start = new CountDownLatch(1);
            var creating = pool.submit(() -> {
                start.await();
                try { return create(service, parent, destination, "racing"); }
                catch (WorkspaceAuthorizationException expected) { return null; }
            });
            var revoking = pool.submit(() -> { start.await(); return service.authorizeWorkspace(parent.id(), root.toString(), false); });
            start.countDown();
            ManagedWorktree result = creating.get(30, TimeUnit.SECONDS);
            assertFalse(revoking.get(30, TimeUnit.SECONDS).authorized());
            assertFalse(service.workspaceAuthorization(parent.id()).authorized());
            if (result == null) {
                assertFalse(Files.exists(destination));
                assertTrue(service.managedWorktrees(parent.id(), 100, 0).isEmpty());
                authorize(service, parent);
                result = create(service, parent, destination, "racing");
            } else {
                assertEquals(ManagedWorktree.State.READY, result.state());
                authorize(service, parent);
            }
            ManagedWorktree worktree = result;
            CountDownLatch removeStart = new CountDownLatch(1);
            var removing = pool.submit(() -> { removeStart.await(); return service.removeManagedWorktree(parent.id(), worktree.id(), destination.toString()); });
            var granting = pool.submit(() -> {
                removeStart.await();
                try { service.authorizeWorkspace(worktree.projectId(), destination.toString(), true); }
                catch (WorktreeConflictException expected) { }
                return true;
            });
            removeStart.countDown();
            assertEquals(ManagedWorktree.State.REMOVED, removing.get(30, TimeUnit.SECONDS).state());
            assertTrue(granting.get(30, TimeUnit.SECONDS));
            assertFalse(service.workspaceAuthorization(worktree.projectId()).authorized());
            assertFalse(Files.exists(destination));
        }
    }

    private static UUID worktreeId(ExecutionService service, UUID parent) { return service.managedWorktrees(parent, 100, 0).getFirst().id(); }

    private static void assertRemovalRefused(ExecutionService service, Project parent, ManagedWorktree worktree) {
        assertThrows(WorktreeConflictException.class, () -> service.removeManagedWorktree(parent.id(), worktree.id(), worktree.workspace()));
        assertTrue(Files.isDirectory(Path.of(worktree.workspace())));
        assertEquals(ManagedWorktree.State.READY, service.managedWorktrees(parent.id(), 100, 0).getFirst().state());
    }

    private Path repository() throws Exception {
        Path root = Files.createDirectory(temporary.resolve("source")).toRealPath();
        git(root, "init");
        Files.writeString(root.resolve("source.txt"), "seed\n");
        git(root, "add", "source.txt");
        git(root, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "commit", "-m", "seed");
        return root;
    }

    private static Project authorized(ExecutionService service, Path root) {
        Project project = service.createProject("Source", root.toString());
        authorize(service, project);
        return project;
    }

    private static void authorize(ExecutionService service, Project project) {
        service.authorizeWorkspace(project.id(), project.workspace().toString(), true);
    }

    private static ManagedWorktree create(ExecutionService service, Project parent, Path target, String branch) {
        return service.createManagedWorktree(parent.id(), "Session checkout", target.toString(), branch, "HEAD", "stub");
    }

    private static String git(Path directory, String... arguments) throws Exception {
        var command = new ArrayList<>(List.of("git", "-C", directory.toString()));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.exitValue(), output);
        return output;
    }

    private static final class NeverStartedRuntime implements AgentRuntime {
        public RuntimeDescriptor descriptor() {
            return new RuntimeDescriptor("external-fixture", "No process execution", "1", Set.of(RuntimeCapability.WORKSPACE_EXECUTION));
        }
        public RuntimeSession openSession(SessionRequest request) { throw new AssertionError("This test must not execute a provider"); }
        public void close() { }
    }
}
