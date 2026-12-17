package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.ExecutionService;
import io.execvori.control.WorkspaceAuthorizationException;
import io.execvori.control.WorktreeConflictException;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.TerminalLease;
import io.execvori.control.store.TerminalLease.Disposition;
import io.execvori.control.store.TerminalLease.State;
import io.execvori.control.teams.TeamProtocol.Policy;
import io.execvori.control.teams.TeamService;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.Session;
import io.execvori.domain.WorkspaceAuthorization;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class TerminalOwnershipTest {
    @TempDir Path temporary;

    @Test
    void terminalReservationBlocksAgentAndEditsWithoutBlockingUnrelatedWorkspaces() throws Exception {
        Path root = Files.createDirectory(temporary.resolve("workspace")).toRealPath();
        Path child = Files.createDirectory(root.resolve("child"));
        Path other = Files.createDirectory(temporary.resolve("unrelated")).toRealPath();
        try (var store = new SqliteExecutionStore(temporary.resolve("state.db"));
             var executions = new ExecutionService(store, 1)) {
            var project = executions.createProject("Owner", root.toString());
            var nested = executions.createProject("Nested", child.toString());
            var outside = executions.createProject("Outside", other.toString());
            var session = executions.createSession(project.id(), "stub");
            var nestedSession = executions.createSession(nested.id(), "stub");
            var outsideSession = executions.createSession(outside.id(), "stub");
            assertThrows(WorkspaceAuthorizationException.class,
                    () -> executions.reserveTerminal(project.id(), UUID.randomUUID()));
            executions.authorizeWorkspace(project.id(), root.toString(), true);
            UUID id = UUID.randomUUID();
            // The default Windows JDK may not supply a stable BasicFileAttributes.fileKey.
            // Verify the fail-closed boundary there, rather than weakening directory identity.
            if (Files.readAttributes(root, java.nio.file.attribute.BasicFileAttributes.class,
                    java.nio.file.LinkOption.NOFOLLOW_LINKS).fileKey() == null) {
                assertThrows(WorkspaceAuthorizationException.class, () -> executions.reserveTerminal(project.id(), id));
                assertTrue(store.findTerminal(id).isEmpty());
                assertFalse(store.hasUnfinishedWorkspaceWork(root.toString()));
                return;
            }
            var lease = executions.reserveTerminal(project.id(), id);
            assertEquals(State.RESERVED, lease.state());
            assertEquals(root.toString(), lease.workspace());
            assertTrue(store.hasUnfinishedWorkspaceWork(root.toString()));
            assertTrue(store.hasUnfinishedWorkspaceWork(child.toString()));
            assertFalse(store.hasUnfinishedWorkspaceWork(other.toString()));
            assertThrows(WorktreeConflictException.class,
                    () -> executions.reserveTerminal(project.id(), UUID.randomUUID()));
            assertThrows(StoreConflictException.class,
                    () -> executions.startRun(session.id(), "blocked", "normal"));
            assertThrows(StoreConflictException.class,
                    () -> executions.startRun(nestedSession.id(), "also blocked", "normal"));
            assertThrows(WorktreeConflictException.class,
                    () -> executions.editWorkspace(project.id(), path -> fail("Edit callback cannot execute")));
            assertEquals(root, executions.inspectWorkspace(project.id(), path -> path));
            assertNotNull(executions.startRun(outsideSession.id(), "independent", "normal"));
            assertThrows(StoreConflictException.class,
                    () -> store.releaseTerminal(id, State.RESERVED, Disposition.OBSERVED_STOPPED, Instant.now()));
            assertEquals(State.RELEASED,
                    store.releaseTerminal(id, State.RESERVED, Disposition.NOT_STARTED, Instant.now()).state());
            assertFalse(store.hasUnfinishedWorkspaceWork(root.toString()));
            assertNotNull(executions.startRun(session.id(), "now admitted", "normal"));
        }
    }

    @Test
    void existingQueuedRunPreventsTerminalIntentAndDoesNotCreatePartialHistory() throws Exception {
        Path root = Files.createDirectory(temporary.resolve("queued")).toRealPath();
        try (var store = new SqliteExecutionStore(temporary.resolve("queued.db"))) {
            var project = project(store, root);
            var grant = grant(store, project);
            var session = store.createSession(new Session(UUID.randomUUID(), project.id(), "stub", Instant.now()));
            store.createRun(new ManagedRun(Run.queued(UUID.randomUUID(), session.id(), Instant.now()), "queued", "normal", null));
            UUID id = UUID.randomUUID();
            assertThrows(StoreConflictException.class, () -> store.reserveTerminal(id, grant, Instant.now()));
            assertTrue(store.findTerminal(id).isEmpty());
            assertTrue(store.listTerminals(project.id(), 10, 0).isEmpty());
        }
    }

    @Test
    void restartRetainsUncertainLaunchIntentAndExactActiveProcessIdentity() throws Exception {
        Path root = Files.createDirectory(temporary.resolve("root")).toRealPath();
        Path second = Files.createDirectory(temporary.resolve("second")).toRealPath();
        Path database = temporary.resolve("restart.db");
        UUID reserved = UUID.randomUUID(), active = UUID.randomUUID();
        Project project, another;
        Instant born = Instant.now().minusSeconds(1);
        try (var store = new SqliteExecutionStore(database)) {
            project = project(store, root);
            another = project(store, second);
            store.reserveTerminal(reserved, grant(store, project), Instant.now());
            store.reserveTerminal(active, grant(store, another), Instant.now());
            var receipt = store.activateTerminal(active, 4321, born, Instant.now());
            assertEquals(State.ACTIVE, receipt.state());
            assertEquals(4321L, receipt.processId());
            assertEquals(born, receipt.processStartedAt());
        }
        try (var store = new SqliteExecutionStore(database)) {
            assertEquals(State.RECOVERY_REQUIRED, store.findTerminal(reserved).orElseThrow().state());
            TerminalLease receipt = store.findTerminal(active).orElseThrow();
            assertEquals(State.RECOVERY_REQUIRED, receipt.state());
            assertEquals(4321L, receipt.processId());
            assertEquals(born, receipt.processStartedAt());
            assertTrue(store.hasUnfinishedWorkspaceWork(root.toString()));
            assertTrue(store.hasUnfinishedWorkspaceWork(second.toString()));
            assertThrows(StoreConflictException.class,
                    () -> store.activateTerminal(reserved, 9, born, Instant.now()));
            assertThrows(StoreConflictException.class,
                    () -> store.releaseTerminal(reserved, State.RESERVED, Disposition.NOT_STARTED, Instant.now()));
            assertThrows(StoreConflictException.class,
                    () -> store.releaseTerminal(active, State.RECOVERY_REQUIRED, Disposition.OBSERVED_STOPPED, Instant.now()));
            var closed = store.releaseTerminal(active, State.RECOVERY_REQUIRED, Disposition.OPERATOR_RECONCILED, Instant.now());
            assertEquals(State.RELEASED, closed.state());
            assertEquals(Disposition.OPERATOR_RECONCILED, closed.disposition());
            assertFalse(store.hasUnfinishedWorkspaceWork(second.toString()));
            assertTrue(store.hasUnfinishedWorkspaceWork(root.toString()));
            assertEquals(List.of(closed), store.listTerminals(another.id(), 10, 0));
        }
    }

    @Test
    void revokeInvalidatesLaunchAndKeepsOwnershipUntilExplicitReconciliation() throws Exception {
        Path root = Files.createDirectory(temporary.resolve("revoked")).toRealPath();
        try (var store = new SqliteExecutionStore(temporary.resolve("revoked.db"))) {
            var project = project(store, root);
            var current = grant(store, project);
            UUID id = UUID.randomUUID();
            store.reserveTerminal(id, current, Instant.now());
            store.saveWorkspaceAuthorization(new WorkspaceAuthorization(project.id(), root.toString(), false, Instant.now()));
            assertEquals(State.RECOVERY_REQUIRED, store.findTerminal(id).orElseThrow().state());
            assertThrows(StoreConflictException.class, () -> store.activateTerminal(id, 123, Instant.now(), Instant.now()));
            assertThrows(StoreConflictException.class, () -> grant(store, project));
            assertThrows(StoreConflictException.class, () -> store.reserveTerminal(UUID.randomUUID(), current, Instant.now()));
            store.releaseTerminal(id, State.RECOVERY_REQUIRED, Disposition.OPERATOR_RECONCILED, Instant.now());
            var replacementGrant = grant(store, project);
            assertNotEquals(current, replacementGrant);
            UUID next = UUID.randomUUID();
            var replacement = store.reserveTerminal(next, replacementGrant, Instant.now());
            assertEquals(State.RESERVED, replacement.state());
            assertEquals(2, store.listTerminals(project.id(), 10, 0).size());
        }
    }

    @Test
    void teamAdoptionCannotBypassTerminalOwnershipAndGovernedWorkspaceRefusesTerminal() throws Exception {
        Path root = Files.createDirectory(temporary.resolve("team-root")).toRealPath();
        Path child = Files.createDirectory(root.resolve("team-child"));
        try (var store = new SqliteExecutionStore(temporary.resolve("team.db"))) {
            var project = project(store, root);
            var nested = project(store, child);
            var grant = grant(store, project);
            var teams = new TeamService(store);
            var team = teams.create("Team", new Policy(List.of("stub"), 0, true, 3600));
            UUID id = UUID.randomUUID();
            store.reserveTerminal(id, grant, Instant.now());
            assertThrows(StoreConflictException.class, () -> teams.assignProject(team.id(), nested.id(), team.revision()));
            assertThrows(StoreConflictException.class, () -> teams.assignProject(team.id(), project.id(), team.revision()));
            store.releaseTerminal(id, State.RESERVED, Disposition.NOT_STARTED, Instant.now());
            teams.assignProject(team.id(), nested.id(), team.revision());
            assertThrows(StoreConflictException.class, () -> store.reserveTerminal(UUID.randomUUID(), grant, Instant.now()));
            assertEquals(1, store.listTerminals(project.id(), 10, 0).size());
        }
    }

    @Test
    void registeredSymlinkAliasCannotAdmitWorkIntoReservedWorkspace() throws Exception {
        Path root = Files.createDirectory(temporary.resolve("real")).toRealPath();
        Path alias = temporary.resolve("alias");
        try { Files.createSymbolicLink(alias, root); }
        catch (Exception unavailable) { Assumptions.assumeTrue(false, "Host cannot create symlinks"); }
        try (var store = new SqliteExecutionStore(temporary.resolve("alias.db"))) {
            var owner = project(store, root);
            var other = project(store, alias);
            var session = store.createSession(new Session(UUID.randomUUID(), other.id(), "stub", Instant.now()));
            var lease = store.reserveTerminal(UUID.randomUUID(), grant(store, owner), Instant.now());
            assertTrue(store.hasUnfinishedWorkspaceWork(alias.toString()));
            assertThrows(StoreConflictException.class, () -> store.createRun(new ManagedRun(
                    Run.queued(UUID.randomUUID(), session.id(), Instant.now()), "alias", "normal", null)));
            store.releaseTerminal(lease.id(), State.RESERVED, Disposition.NOT_STARTED, Instant.now());
            assertFalse(store.hasUnfinishedWorkspaceWork(alias.toString()));
        }
    }

    @Test
    void observedStopReleasesOnlyTheExactActiveLeaseAndCannotReuseAnOldReceipt() throws Exception {
        Path root = Files.createDirectory(temporary.resolve("stop")).toRealPath();
        try (var store = new SqliteExecutionStore(temporary.resolve("stop.db"))) {
            var project = project(store, root);
            var grant = grant(store, project);
            UUID id = UUID.randomUUID();
            store.reserveTerminal(id, grant, Instant.now());
            store.activateTerminal(id, 22, Instant.now(), Instant.now());
            var released = store.releaseTerminal(id, State.ACTIVE, Disposition.OBSERVED_STOPPED, Instant.now());
            assertEquals(Disposition.OBSERVED_STOPPED, released.disposition());
            var next = store.reserveTerminal(UUID.randomUUID(), grant, Instant.now());
            assertThrows(StoreConflictException.class, () -> store.releaseTerminal(id, State.ACTIVE, Disposition.OBSERVED_STOPPED, Instant.now()));
            assertEquals(State.RESERVED, store.findTerminal(next.id()).orElseThrow().state());
            assertTrue(store.hasUnfinishedWorkspaceWork(root.toString()));
        }
    }

    private Project project(SqliteExecutionStore store, Path path) {
        return store.createProject(new Project(UUID.randomUUID(), "Fixture", path, Instant.now()));
    }

    private WorkspaceAuthorization grant(SqliteExecutionStore store, Project project) {
        return store.saveWorkspaceAuthorization(new WorkspaceAuthorization(project.id(),
                project.workspace().toString(), true, Instant.now()));
    }
}
