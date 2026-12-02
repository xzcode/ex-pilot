package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.ExecutionService;
import io.execvori.control.WorkspaceAuthorizationException;
import io.execvori.control.WorktreeConflictException;
import io.execvori.control.store.StoreConflictException;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.ManagedWorktree;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.domain.WorkspaceAuthorization;
import io.execvori.runtime.spi.AgentRuntime;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeCapability;
import io.execvori.runtime.spi.RuntimeDescriptor;
import io.execvori.runtime.spi.RuntimeEvent;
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
import java.util.function.Consumer;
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
    void aliasGuardAndUnfinishedRunPreventRemovalUntilBothAreExplicitlyResolved() throws Exception {
        Path root = repository(), destination = root.getParent().resolve("aliased-checkout");
        Path database = temporary.resolve("alias-guard.db");
        AliasFixture fixture;
        UUID runId = UUID.randomUUID();
        try (var store = new SqliteExecutionStore(database);
             var service = new ExecutionService(store, 1, List.of(new NeverStartedRuntime()))) {
            fixture = aliasFixture(service, root, destination, destination);
            assertFalse(service.workspaceAuthorization(fixture.worktree().projectId()).authorized());
        }
        try (var store = new SqliteExecutionStore(database)) {
            Instant now = Instant.now();
            store.createRun(new ManagedRun(Run.queued(runId, fixture.session().id(), now), "Alias owner", "normal", null));
            store.claimRun(runId, destination.toString(), now);
            assertThrows(StoreConflictException.class, () -> store.transitionManagedWorktree(fixture.worktree().id(),
                    ManagedWorktree.State.READY, ManagedWorktree.State.REMOVING, null, Instant.now()));
            assertEquals(ManagedWorktree.State.READY, store.findManagedWorktree(fixture.worktree().id()).orElseThrow().state());
            assertEquals(runId, store.findWorkspaceGuard(fixture.alias().id()).orElseThrow().runId());
        }
        try (var store = new SqliteExecutionStore(database);
             var service = new ExecutionService(store, 1, List.of(new NeverStartedRuntime()))) {
            assertEquals(RunState.PAUSED, service.run(runId).run().state());
            assertRemovalRefused(service, service.project(fixture.worktree().parentProjectId()), fixture.worktree());
            assertNotNull(service.executionGuard(fixture.alias().id()));
            service.reconcileWorkspace(fixture.alias().id(), runId, true);
            assertRemovalRefused(service, service.project(fixture.worktree().parentProjectId()), fixture.worktree());
            service.cancel(runId);
            assertEquals(ManagedWorktree.State.REMOVED, service.removeManagedWorktree(fixture.worktree().parentProjectId(),
                    fixture.worktree().id(), destination.toString()).state());
            assertFalse(Files.exists(destination));
        }
    }

    @Test
    void persistedRemovalAndRecoveryReserveNestedAliasPathsAgainstNewGrantsSessionsAndRuns() throws Exception {
        Path root = repository(), destination = root.getParent().resolve("reserved-checkout");
        Path database = temporary.resolve("alias-reservation.db");
        AliasFixture fixture;
        try (var store = new SqliteExecutionStore(database);
             var service = new ExecutionService(store, 1, List.of(new NeverStartedRuntime()))) {
            fixture = aliasFixture(service, root, destination, destination.resolve("nested"));
        }
        try (var store = new SqliteExecutionStore(database)) {
            store.transitionManagedWorktree(fixture.worktree().id(), ManagedWorktree.State.READY,
                    ManagedWorktree.State.REMOVING, null, Instant.now());
            for (boolean interrupted : List.of(false, true)) {
                if (interrupted) store.recoverInterruptedWorktrees(Instant.now());
                assertThrows(StoreConflictException.class, () -> store.saveWorkspaceAuthorization(new WorkspaceAuthorization(
                        fixture.alias().id(), fixture.alias().workspace().toString(), true, Instant.now())));
                assertThrows(StoreConflictException.class, () -> store.createSession(new Session(UUID.randomUUID(),
                        fixture.alias().id(), "external-fixture", Instant.now())));
                assertThrows(StoreConflictException.class, () -> store.createRun(new ManagedRun(
                        Run.queued(UUID.randomUUID(), fixture.session().id(), Instant.now()), "Racing alias", "normal", null)));
            }
            assertTrue(Files.isDirectory(destination), "A durable intent does not silently delete or reconcile files");
            assertFalse(store.findWorkspaceAuthorization(fixture.worktree().projectId()).map(WorkspaceAuthorization::authorized).orElse(false));
        }
    }

    @Test
    void removalAndAliasSubmissionHaveOneAtomicOrdering() throws Exception {
        Path root = repository(), destination = root.getParent().resolve("alias-race");
        Path database = temporary.resolve("alias-race.db");
        AliasFixture fixture;
        try (var store = new SqliteExecutionStore(database);
             var service = new ExecutionService(store, 1, List.of(new NeverStartedRuntime()))) {
            fixture = aliasFixture(service, root, destination, destination);
        }
        try (var store = new SqliteExecutionStore(database); var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            CountDownLatch start = new CountDownLatch(1);
            UUID runId = UUID.randomUUID();
            var removing = pool.submit(() -> {
                start.await();
                try {
                    store.transitionManagedWorktree(fixture.worktree().id(), ManagedWorktree.State.READY,
                            ManagedWorktree.State.REMOVING, null, Instant.now());
                    return true;
                } catch (StoreConflictException blocked) { return false; }
            });
            var admitting = pool.submit(() -> {
                start.await();
                try {
                    store.createRun(new ManagedRun(Run.queued(runId, fixture.session().id(), Instant.now()),
                            "Concurrent alias admission", "normal", null));
                    return true;
                } catch (StoreConflictException blocked) { return false; }
            });
            start.countDown();
            boolean removed = removing.get(10, TimeUnit.SECONDS), admitted = admitting.get(10, TimeUnit.SECONDS);
            assertNotEquals(removed, admitted, "A committed removal and new alias execution cannot both win");
            assertEquals(admitted, store.findRun(runId).isPresent());
            assertEquals(removed ? ManagedWorktree.State.REMOVING : ManagedWorktree.State.READY,
                    store.findManagedWorktree(fixture.worktree().id()).orElseThrow().state());
            if (admitted) {
                store.claimRun(runId, destination.toString(), Instant.now());
                assertTrue(store.findWorkspaceGuard(fixture.alias().id()).isPresent());
                assertThrows(StoreConflictException.class, () -> store.transitionManagedWorktree(fixture.worktree().id(),
                        ManagedWorktree.State.READY, ManagedWorktree.State.REMOVING, null, Instant.now()));
            }
        }
    }

    @Test
    void aliasRuntimeCleanupKeepsTheCheckoutAfterItsTerminalEventReleasedTheDurableGuard() throws Exception {
        Path root = repository(), destination = root.getParent().resolve("alias-cleanup");
        ClosingRuntime runtime = new ClosingRuntime();
        ManagedWorktree worktree;
        try (var store = new SqliteExecutionStore(temporary.resolve("alias-cleanup.db"))) {
            try (var service = new ExecutionService(store, 1, List.of(runtime))) {
                Project parent = authorized(service, root);
                worktree = service.createManagedWorktree(parent.id(), "Closing checkout", destination.toString(),
                        "alias-cleanup", "HEAD", runtime.descriptor().id());
                Project alias = service.createProject("Closing alias", destination.toString());
                authorize(service, alias);
                Session session = service.createSession(alias.id(), runtime.descriptor().id());
                ManagedRun run = service.startRun(session.id(), "Observe cleanup ownership", "normal");
                try {
                    assertTrue(runtime.closing.await(10, TimeUnit.SECONDS));
                    assertEquals(RunState.SUCCEEDED, service.run(run.run().id()).run().state());
                    assertNull(service.executionGuard(alias.id()), "This case specifically exercises the remaining in-memory owner");
                    assertRemovalRefused(service, parent, worktree);
                } finally { runtime.release.countDown(); }
            }
            try (var service = new ExecutionService(store, 1, List.of(new NeverStartedRuntime()))) {
                assertEquals(ManagedWorktree.State.REMOVED, service.removeManagedWorktree(worktree.parentProjectId(),
                        worktree.id(), destination.toString()).state());
            }
        } finally { runtime.release.countDown(); }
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

    private record AliasFixture(ManagedWorktree worktree, Project alias, Session session) { }

    private static AliasFixture aliasFixture(ExecutionService service, Path root, Path destination, Path aliasWorkspace) throws Exception {
        Project parent = authorized(service, root);
        ManagedWorktree worktree = service.createManagedWorktree(parent.id(), "Aliased checkout", destination.toString(),
                "alias-fixture", "HEAD", "external-fixture");
        if (!aliasWorkspace.equals(destination)) Files.createDirectories(aliasWorkspace);
        Project alias = service.createProject("Independent alias", aliasWorkspace.toString());
        authorize(service, alias);
        return new AliasFixture(worktree, alias, service.createSession(alias.id(), "external-fixture"));
    }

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

    private static final class ClosingRuntime implements AgentRuntime {
        final CountDownLatch closing = new CountDownLatch(1), release = new CountDownLatch(1);
        @Override public RuntimeDescriptor descriptor() {
            return new RuntimeDescriptor("closing-fixture", "Controlled close boundary", "1", Set.of(RuntimeCapability.WORKSPACE_EXECUTION));
        }
        @Override public RuntimeSession openSession(SessionRequest request) {
            return new RuntimeSession() {
                private final Session session = new Session(UUID.randomUUID(), request.project().id(), descriptor().id(), Instant.now());
                @Override public Session session() { return session; }
                @Override public Run execute(RunRequest input, Consumer<RuntimeEvent> observer, CancellationToken cancellation) {
                    Instant now = Instant.now();
                    observer.accept(new RuntimeEvent(UUID.randomUUID(), input.runId(), 1, now, descriptor().id(), 1,
                            EventType.RUN_FINISHED, new EventPayload.RunFinished(RunState.SUCCEEDED, "Controlled completed result")));
                    return new Run(input.runId(), session.id(), RunState.SUCCEEDED, now, now);
                }
                @Override public void cancel() { }
                @Override public void close() {
                    closing.countDown();
                    try { assertTrue(release.await(10, TimeUnit.SECONDS), "Fixture close was not released"); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new AssertionError(interrupted); }
                }
            };
        }
        @Override public void close() { release.countDown(); }
    }
}
