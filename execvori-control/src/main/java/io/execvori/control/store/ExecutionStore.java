package io.execvori.control.store;

import io.execvori.domain.Approval;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Project;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RuntimeEvent;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Durable transaction boundary. Returned events are committed before they become visible. */
public interface ExecutionStore extends AutoCloseable {
    Project createProject(Project project);
    Optional<Project> findProject(UUID id);
    List<Project> listProjects(int limit, long offset);
    Session createSession(Session session);
    Optional<Session> findSession(UUID id);
    List<Session> listSessions(UUID projectId, int limit, long offset);
    ManagedRun createRun(ManagedRun run);
    Optional<ManagedRun> findRun(UUID id);
    List<ManagedRun> listRuns(UUID sessionId, int limit, long offset);
    List<ManagedRun> queuedRuns(int limit);
    RuntimeEvent append(UUID runId, UUID eventId, String source, EventType type, EventPayload payload,
                        RunState expected, RunState next, Instant now);
    Approval requestApproval(UUID runId, UUID approvalId, String description, Instant now);
    Approval decideApproval(UUID approvalId, boolean approved, Instant now);
    Optional<Approval> findApproval(UUID id);
    List<Approval> listApprovals(UUID runId);
    ManagedRun cancelRun(UUID runId, Instant now);
    List<ManagedRun> recoverInterrupted(Instant now);
    EventPage readEvents(UUID runId, long after, int limit);
    @Override
    void close();
}
