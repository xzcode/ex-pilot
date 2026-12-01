package io.execvori.storage;

import static io.execvori.control.access.RemoteAccessProtocol.*;
import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.ExecutionService;
import io.execvori.control.access.RemoteAccessException;
import io.execvori.control.access.RemoteAccessService;
import io.execvori.control.access.RemoteAccessStore;
import io.execvori.control.store.ExecutionStore;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.domain.Approval;
import io.execvori.domain.ApprovalStatus;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Project;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(20)
class RemoteAccessLifecycleTest {
    @TempDir Path directory;

    @Test
    void oneUsePairingIsAtomicAcrossServiceInstancesAndDoesNotPersistBearerSecrets() throws Exception {
        Path database;
        String invitationSecret;
        String sessionSecret;
        String csrf;
        try (var f = new Fixture()) {
            database = f.database;
            var invite = f.invite(Role.OPERATOR, f.allowed.id());
            invitationSecret = invite.token();
            var second = new RemoteAccessService(f.store, f.executions, f.clock);
            assertSame(f.store.remoteAccessGate(), f.store.remoteAccessGate());
            CountDownLatch start = new CountDownLatch(1);
            try (var threads = Executors.newFixedThreadPool(2)) {
                var first = threads.submit(() -> pairAfter(start, f.access, invite.token()));
                var next = threads.submit(() -> pairAfter(start, second, invite.token()));
                start.countDown();
                List<Object> results = List.of(first.get(5, TimeUnit.SECONDS), next.get(5, TimeUnit.SECONDS));
                assertEquals(1, results.stream().filter(Enrollment.class::isInstance).count());
                assertEquals(1, results.stream().filter(RemoteAccessException.class::isInstance).count());
                Enrollment enrolled = (Enrollment) results.stream().filter(Enrollment.class::isInstance).findFirst().orElseThrow();
                RemoteAccessException rejected = (RemoteAccessException) results.stream().filter(RemoteAccessException.class::isInstance).findFirst().orElseThrow();
                assertEquals(401, rejected.status());
                sessionSecret = enrolled.credential();
                csrf = enrolled.csrfToken();
                assertEquals(enrolled.device().id(), f.access.authenticate(sessionSecret).id());
                assertNotEquals(sessionSecret, invitationSecret);
                assertNotEquals(sessionSecret, csrf);
                assertEquals(csrf, f.access.csrfToken(sessionSecret));
                assertEquals(1, f.access.devices(100, 0).size());
                var retained = f.access.invitations(100, 0).getFirst();
                assertEquals(enrolled.device().id(), retained.deviceId());
                assertNotNull(retained.consumedAt());
                assertFalse(retained.toString().contains(invitationSecret));
                assertFalse(enrolled.device().toString().contains(sessionSecret));
                assertFalse(f.access.audit(100, 0).toString().contains(csrf));
                assertStatus(401, () -> f.access.authenticate(invitationSecret));
                assertStatus(401, () -> f.access.pair(sessionSecret));
            }
        }
        // All stores are closed, so the authoritative SQLite file contains committed token hashes only.
        String bytes = new String(Files.readAllBytes(database), StandardCharsets.ISO_8859_1);
        assertFalse(bytes.contains(invitationSecret));
        assertFalse(bytes.contains(sessionSecret));
        assertFalse(bytes.contains(csrf));
    }

    @Test
    void pairingRollbackDoesNotConsumeTheInvitationOrPublishAHalfEnrolledDevice() throws Exception {
        try (var f = new Fixture()) {
            var invitation = f.invite(Role.VIEWER, f.allowed.id());
            f.sql("CREATE TRIGGER fail_pair_audit BEFORE INSERT ON access_audit WHEN NEW.action='PAIRED' "
                    + "BEGIN SELECT RAISE(ABORT,'fixture'); END");
            assertThrows(StoreException.class, () -> f.access.pair(invitation.token()));
            assertTrue(f.access.devices(100, 0).isEmpty());
            assertNull(f.access.invitations(100, 0).getFirst().consumedAt());
            assertNull(f.access.invitations(100, 0).getFirst().deviceId());
            f.sql("DROP TRIGGER fail_pair_audit");
            var enrolled = f.access.pair(invitation.token());
            assertEquals(enrolled.device().id(), f.access.authenticate(enrolled.credential()).id());
            assertStatus(401, () -> f.access.pair(invitation.token()));
        }
    }

    @Test
    void sessionsAndCsrfSurviveReopenButRevocationAndLogoutRemainDurable() throws Exception {
        Path database;
        MutableClock clock;
        Enrollment first;
        Enrollment second;
        try (var f = new Fixture()) {
            database = f.database; clock = f.clock;
            first = f.access.pair(f.invite(Role.OPERATOR, f.allowed.id()).token());
            second = f.access.pair(f.invite(Role.VIEWER, f.allowed.id()).token());
        }
        try (var store = new SqliteExecutionStore(database); var executions = new ExecutionService(store, 2)) {
            var access = new RemoteAccessService(store, executions, clock);
            assertEquals(first.device(), access.authenticate(first.credential()));
            assertEquals(first.csrfToken(), access.csrfToken(first.credential()));
            assertNotNull(access.revokeDevice(first.device().id()).revokedAt());
            assertStatus(401, () -> access.authenticate(first.credential()));
            assertNotNull(access.logout(second.credential()).revokedAt());
            assertStatus(401, () -> access.csrfToken(second.credential()));
        }
        try (var store = new SqliteExecutionStore(database); var executions = new ExecutionService(store, 2)) {
            var access = new RemoteAccessService(store, executions, clock);
            assertStatus(401, () -> access.authenticate(first.credential()));
            assertStatus(401, () -> access.authenticate(second.credential()));
            assertEquals(2, access.devices(100, 0).size());
            assertTrue(access.audit(100, 0).stream().anyMatch(a -> a.action() == AuditAction.LOGOUT && a.deviceId().equals(second.device().id())));
        }
    }

    @Test
    void invitationAndAbsoluteSessionExpiryAreEnforcedWithoutSlidingRenewal() throws Exception {
        try (var f = new Fixture()) {
            var invite = f.access.createInvitation("Expired invitation", Role.VIEWER, List.of(f.allowed.id()), 30, 60);
            f.clock.advance(30);
            assertStatus(401, () -> f.access.pair(invite.token()));
            var revoked = f.invite(Role.VIEWER, f.allowed.id());
            assertNotNull(f.access.revokeInvitation(revoked.id()).revokedAt());
            assertStatus(401, () -> f.access.pair(revoked.token()));
            var enrolled = f.access.pair(f.access.createInvitation("Absolute session", Role.OPERATOR,
                    List.of(f.allowed.id()), 30, 60).token());
            f.clock.advance(59);
            assertEquals(enrolled.device().expiresAt(), f.access.authenticate(enrolled.credential()).expiresAt());
            assertEquals(1, f.access.projects(enrolled.credential(), 100, 0).size());
            f.clock.advance(1);
            assertStatus(401, () -> f.access.authenticate(enrolled.credential()));
            assertStatus(401, () -> f.access.projects(enrolled.credential(), 100, 0));
        }
    }

    @Test
    void everyResourcePathChecksProjectScopeAndViewerCannotMutate() throws Exception {
        try (var f = new Fixture()) {
            Session allowedSession = f.executions.createSession(f.allowed.id(), "stub");
            Session hiddenSession = f.executions.createSession(f.hidden.id(), "stub");
            ManagedRun allowedRun = f.executions.startRun(allowedSession.id(), "Visible fixture", "wait");
            ManagedRun hiddenRun = f.executions.startRun(hiddenSession.id(), "Hidden fixture", "wait");
            await(() -> f.executions.run(allowedRun.run().id()).run().state() == RunState.RUNNING
                    && f.executions.run(hiddenRun.run().id()).run().state() == RunState.RUNNING);
            // RUNNING is claimed before the wait fixture commits its initial text. Let both
            // startup writes finish before injecting timestamped artifact events.
            await(() -> f.executions.events(allowedRun.run().id(), 0, 100).events().stream()
                    .anyMatch(event -> event.type() == EventType.TEXT_DELTA)
                    && f.executions.events(hiddenRun.run().id(), 0, 100).events().stream()
                    .anyMatch(event -> event.type() == EventType.TEXT_DELTA));
            UUID visibleArtifact = UUID.randomUUID(), hiddenArtifact = UUID.randomUUID();
            f.store.append(allowedRun.run().id(), visibleArtifact, "fixture", EventType.ARTIFACT,
                    new EventPayload.Artifact("visible.txt", "text/plain", "Reviewed output 中文", false, "fixture"),
                    RunState.RUNNING, RunState.RUNNING, Instant.now());
            f.store.append(hiddenRun.run().id(), hiddenArtifact, "fixture", EventType.ARTIFACT,
                    new EventPayload.Artifact("private.txt", "text/plain", "Unshared project content", false, "fixture"),
                    RunState.RUNNING, RunState.RUNNING, Instant.now());
            var viewer = f.access.pair(f.invite(Role.VIEWER, f.allowed.id()).token());
            var operator = f.access.pair(f.invite(Role.OPERATOR, f.allowed.id()).token());
            String credential = viewer.credential();
            assertEquals(List.of(f.allowed.id()), f.access.projects(credential, 100, 0).stream().map(ProjectView::id).toList());
            assertTrue(f.access.projects(credential, 100, 1).isEmpty());
            assertEquals(allowedSession, f.access.session(credential, allowedSession.id()));
            assertEquals(1, f.access.runs(credential, allowedSession.id(), 100, 0).size());
            assertEquals("Reviewed output 中文", f.access.artifactContent(credential, allowedRun.run().id(), visibleArtifact));
            assertEquals(1, f.access.artifacts(credential, allowedRun.run().id()).size());
            assertFalse(f.access.events(credential, allowedRun.run().id(), 0, 100).events().isEmpty());
            assertStatus(404, () -> f.access.sessions(credential, f.hidden.id(), 100, 0));
            assertStatus(404, () -> f.access.session(credential, hiddenSession.id()));
            assertStatus(404, () -> f.access.runs(credential, hiddenSession.id(), 100, 0));
            assertStatus(404, () -> f.access.run(credential, hiddenRun.run().id()));
            assertStatus(404, () -> f.access.events(credential, hiddenRun.run().id(), 0, 100));
            assertStatus(404, () -> f.access.approvals(credential, hiddenRun.run().id()));
            assertStatus(404, () -> f.access.artifacts(credential, hiddenRun.run().id()));
            assertStatus(404, () -> f.access.artifactContent(credential, hiddenRun.run().id(), hiddenArtifact));
            assertStatus(404, () -> f.access.cancel(operator.credential(), hiddenRun.run().id()));
            assertStatus(403, () -> f.access.cancel(credential, allowedRun.run().id()));
            assertEquals(RunState.RUNNING, f.executions.run(allowedRun.run().id()).run().state());
            assertEquals(RunState.RUNNING, f.executions.run(hiddenRun.run().id()).run().state());
            assertThrows(IllegalArgumentException.class, () -> f.access.runs(credential, null, 100, 0));
            assertThrows(IllegalArgumentException.class, () -> f.access.projects(credential, 0, 0));
            assertThrows(IllegalArgumentException.class, () -> f.access.events(credential, allowedRun.run().id(), -1, 100));
            f.access.revokeDevice(viewer.device().id());
            assertStatus(401, () -> f.access.events(credential, allowedRun.run().id(), 0, 100));
        }
    }

    @Test
    void exactApprovalAndCancellationUseExistingControlAndAuditOnlySafeMetadata() throws Exception {
        try (var f = new Fixture()) {
            Session allowedSession = f.executions.createSession(f.allowed.id(), "stub");
            Session hiddenSession = f.executions.createSession(f.hidden.id(), "stub");
            ManagedRun allowedRun = f.executions.startRun(allowedSession.id(), "Approved task", "approval");
            ManagedRun hiddenRun = f.executions.startRun(hiddenSession.id(), "Hidden approval", "approval");
            await(() -> !f.executions.approvals(allowedRun.run().id()).isEmpty()
                    && !f.executions.approvals(hiddenRun.run().id()).isEmpty());
            Approval allowed = f.executions.approvals(allowedRun.run().id()).getFirst();
            Approval hidden = f.executions.approvals(hiddenRun.run().id()).getFirst();
            var viewer = f.access.pair(f.invite(Role.VIEWER, f.allowed.id()).token());
            var operator = f.access.pair(f.invite(Role.OPERATOR, f.allowed.id()).token());
            assertStatus(403, () -> f.access.decide(viewer.credential(), allowed.id(), true));
            assertStatus(404, () -> f.access.decide(operator.credential(), hidden.id(), true));
            assertEquals(ApprovalStatus.PENDING, f.store.findApproval(hidden.id()).orElseThrow().status());
            assertEquals(ApprovalStatus.APPROVED, f.access.decide(operator.credential(), allowed.id(), true).status());
            await(() -> f.executions.run(allowedRun.run().id()).run().state().isTerminal());
            assertEquals(RunState.SUCCEEDED, f.access.run(operator.credential(), allowedRun.run().id()).run().state());
            ManagedRun waiting = f.executions.startRun(allowedSession.id(), "Cancel task", "wait");
            await(() -> f.executions.run(waiting.run().id()).run().state() == RunState.RUNNING);
            f.access.cancel(operator.credential(), waiting.run().id());
            await(() -> f.executions.run(waiting.run().id()).run().state() == RunState.CANCELED);
            List<AuditEntry> audit = f.access.audit(100, 0);
            assertTrue(audit.stream().anyMatch(a -> a.action() == AuditAction.APPROVAL_ALLOW && a.resourceId().equals(allowed.id())
                    && a.deviceId().equals(operator.device().id()) && a.outcome() == AuditOutcome.SUCCEEDED));
            assertTrue(audit.stream().anyMatch(a -> a.action() == AuditAction.RUN_CANCEL && a.resourceId().equals(waiting.run().id())
                    && a.outcome() == AuditOutcome.SUCCEEDED));
            assertFalse(audit.toString().contains(operator.credential()));
            assertFalse(audit.toString().contains(operator.csrfToken()));
            assertFalse(audit.toString().contains("Approved task"));
            f.access.revokeDevice(operator.device().id());
            assertStatus(401, () -> f.access.decide(operator.credential(), hidden.id(), false));
            assertStatus(401, () -> f.access.cancel(operator.credential(), hiddenRun.run().id()));
            assertEquals(ApprovalStatus.PENDING, f.store.findApproval(hidden.id()).orElseThrow().status());
        }
    }

    @Test
    void revokeIsOrderedWithAnAuthorizedActionWithoutHoldingTheStoreMonitor() throws Exception {
        try (var f = new Fixture()) {
            Session session = f.executions.createSession(f.allowed.id(), "stub");
            ManagedRun run = f.executions.startRun(session.id(), "Ordered cancellation", "wait");
            await(() -> f.executions.run(run.run().id()).run().state() == RunState.RUNNING);
            var enrolled = f.access.pair(f.invite(Role.OPERATOR, f.allowed.id()).token());
            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1), revoked = new CountDownLatch(1);
            ExecutionStore coordinated = (ExecutionStore) Proxy.newProxyInstance(ExecutionStore.class.getClassLoader(),
                    new Class<?>[] {ExecutionStore.class, RemoteAccessStore.class}, (proxy, method, args) -> {
                        if (method.getName().equals("findRun")) {
                            assertFalse(Thread.holdsLock(f.store), "Access must not invert JDBC monitor and dispatch gate order");
                            entered.countDown();
                            if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("Cancellation was not released");
                        }
                        try { return method.invoke(f.store, args); }
                        catch (InvocationTargetException error) { throw error.getCause(); }
                    });
            var access = new RemoteAccessService(coordinated, f.executions, f.clock);
            try (var threads = Executors.newFixedThreadPool(2)) {
                var cancellation = threads.submit(() -> access.cancel(enrolled.credential(), run.run().id()));
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                var revocation = threads.submit(() -> { try { return f.access.revokeDevice(enrolled.device().id()); } finally { revoked.countDown(); } });
                try { assertFalse(revoked.await(100, TimeUnit.MILLISECONDS)); }
                finally { release.countDown(); }
                cancellation.get(5, TimeUnit.SECONDS);
                assertNotNull(revocation.get(5, TimeUnit.SECONDS).revokedAt());
            } finally { release.countDown(); }
            assertStatus(401, () -> access.cancel(enrolled.credential(), run.run().id()));
            assertEquals(RunState.CANCELED, f.executions.run(run.run().id()).run().state());
        }
    }

    @Test
    void outcomeWriteFailureRetainsRequestedAuditAndNeverHidesTheCommittedControlResult() throws Exception {
        Path database;
        UUID runId;
        try (var f = new Fixture()) {
            database = f.database;
            Session session = f.executions.createSession(f.allowed.id(), "stub");
            ManagedRun run = f.executions.startRun(session.id(), "Cancellation with lost outcome", "wait");
            runId = run.run().id();
            await(() -> f.executions.run(runId).run().state() == RunState.RUNNING);
            var enrolled = f.access.pair(f.invite(Role.OPERATOR, f.allowed.id()).token());
            f.sql("CREATE TRIGGER fail_cancel_outcome BEFORE UPDATE OF outcome ON access_audit WHEN NEW.action='RUN_CANCEL' "
                    + "BEGIN SELECT RAISE(ABORT,'fixture'); END");
            assertThrows(StoreException.class, () -> f.access.cancel(enrolled.credential(), runId));
            assertEquals(RunState.CANCELED, f.executions.run(runId).run().state());
            var audit = f.access.audit(100, 0).stream().filter(a -> a.action() == AuditAction.RUN_CANCEL).findFirst().orElseThrow();
            assertEquals(AuditOutcome.REQUESTED, audit.outcome());
            assertNull(audit.completedAt());
        }
        try (var store = new SqliteExecutionStore(database)) {
            assertEquals(RunState.CANCELED, store.findRun(runId).orElseThrow().run().state());
            assertEquals(AuditOutcome.REQUESTED, store.listAccessAudit(100, 0).stream()
                    .filter(a -> a.action() == AuditAction.RUN_CANCEL).findFirst().orElseThrow().outcome());
        }
    }

    @Test
    void remoteNodeCancellationCannotBypassWorkflowOwnership() throws Exception {
        try (var f = new Fixture()) {
            Session session = f.executions.createSession(f.allowed.id(), "stub");
            ManagedRun run = f.executions.startRun(session.id(), "Owned graph task", "wait");
            await(() -> f.executions.run(run.run().id()).run().state() == RunState.RUNNING);
            var enrolled = f.access.pair(f.invite(Role.OPERATOR, f.allowed.id()).token());
            // Only the ownership lookup is substituted; cancellation and retained run remain real.
            ExecutionStore owned = (ExecutionStore) Proxy.newProxyInstance(ExecutionStore.class.getClassLoader(),
                    new Class<?>[] {ExecutionStore.class, RemoteAccessStore.class}, (proxy, method, args) -> {
                        if (method.getName().equals("workflowForRun")) return java.util.Optional.of(UUID.randomUUID());
                        try { return method.invoke(f.store, args); }
                        catch (InvocationTargetException error) { throw error.getCause(); }
                    });
            var access = new RemoteAccessService(owned, f.executions, f.clock);
            assertStatus(409, () -> access.cancel(enrolled.credential(), run.run().id()));
            assertEquals(RunState.RUNNING, f.executions.run(run.run().id()).run().state());
            assertNull(f.executions.run(run.run().id()).cancellationRequestedAt());
            assertFalse(f.access.audit(100, 0).stream().anyMatch(a -> a.action() == AuditAction.RUN_CANCEL));
        }
    }

    @Test
    void invitationsRejectUnreviewableNamesAndInvalidOrDuplicateScopes() throws Exception {
        try (var f = new Fixture()) {
            assertThrows(IllegalArgumentException.class, () -> f.invite(Role.VIEWER));
            assertThrows(IllegalArgumentException.class, () -> f.invite(Role.VIEWER, f.allowed.id(), f.allowed.id()));
            assertThrows(IllegalArgumentException.class, () -> f.access.createInvitation("broken\uD800", Role.VIEWER,
                    List.of(f.allowed.id()), 60, 600));
            assertThrows(IllegalArgumentException.class, () -> f.access.createInvitation("line\nname", Role.VIEWER,
                    List.of(f.allowed.id()), 60, 600));
            assertThrows(IllegalArgumentException.class, () -> f.access.createInvitation("Short", Role.VIEWER,
                    List.of(f.allowed.id()), 29, 600));
            var unicode = f.access.createInvitation("手机 📱", Role.VIEWER, List.of(f.allowed.id()), 60, 600);
            assertEquals("手机 📱", f.access.pair(unicode.token()).device().name());
            assertStatus(401, () -> f.access.pair("not-a-token"));
            assertStatus(401, () -> f.access.authenticate(null));
        }
    }

    private static Object pairAfter(CountDownLatch start, RemoteAccessService access, String token) throws Exception {
        assertTrue(start.await(5, TimeUnit.SECONDS));
        try { return access.pair(token); }
        catch (RemoteAccessException rejected) { return rejected; }
    }

    private static void assertStatus(int status, Runnable operation) {
        assertEquals(status, assertThrows(RemoteAccessException.class, operation::run).status());
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) fail("Fixture state did not become ready");
            Thread.sleep(10);
        }
    }

    private final class Fixture implements AutoCloseable {
        final Path database = directory.resolve(UUID.randomUUID() + ".db");
        final MutableClock clock = new MutableClock();
        final SqliteExecutionStore store = new SqliteExecutionStore(database);
        final ExecutionService executions = new ExecutionService(store, 4);
        final RemoteAccessService access = new RemoteAccessService(store, executions, clock);
        final Project allowed = executions.createProject("Allowed", directory.resolve("allowed").toString());
        final Project hidden = executions.createProject("Hidden", directory.resolve("hidden").toString());
        Invitation invite(Role role, UUID... projects) {
            return access.createInvitation("Supervision device", role, List.of(projects), 60, 600);
        }
        void sql(String command) throws Exception {
            try (var db = DriverManager.getConnection("jdbc:sqlite:" + database); var statement = db.createStatement()) {
                statement.execute(command);
            }
        }
        @Override public void close() { executions.close(); store.close(); }
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-01T00:00:00Z"));
        void advance(long seconds) { now.updateAndGet(previous -> previous.plusSeconds(seconds)); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now.get(); }
    }
}
