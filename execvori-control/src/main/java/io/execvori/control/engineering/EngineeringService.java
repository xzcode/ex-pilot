package io.execvori.control.engineering;

import static io.execvori.control.engineering.EngineeringProtocol.*;

import io.execvori.control.ExecutionService;
import io.execvori.control.store.ExecutionStore;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Local engineering authority: fixed host catalog, immutable attempts and explicit evidence review. */
public final class EngineeringService {
    private final ExecutionService executions;
    private final EngineeringStore store;
    private final EngineeringCatalog catalog;

    public EngineeringService(ExecutionStore store, ExecutionService executions, EngineeringCatalog catalog) {
        if (!(Objects.requireNonNull(store) instanceof EngineeringStore engineering)) throw new IllegalArgumentException("Engineering persistence is unavailable");
        this.store = engineering;
        this.executions = Objects.requireNonNull(executions);
        this.catalog = Objects.requireNonNull(catalog);
    }

    public boolean enabled() { return catalog.enabled(); }
    public List<EngineeringCatalog.ProfileView> profiles() { return catalog.enabled() ? catalog.profiles() : List.of(); }
    public List<Execution> executions(UUID projectId, int limit, long offset) {
        executions.project(projectId);
        return store.listEngineeringExecutions(projectId, limit, offset);
    }
    public Execution execution(UUID id) {
        return store.findExecution(Objects.requireNonNull(id)).orElseThrow(() -> new StoreNotFoundException("Engineering execution not found"));
    }

    /** Only a catalog identifier and reviewed source are accepted; HTTP clients supply no commands. */
    public Execution submit(UUID projectId, String profileId, String name, UUID sourceExecutionId, String idempotencyKey) {
        Objects.requireNonNull(projectId); EngineeringProtocol.profileId(profileId); text(name, "name", 256);
        String fingerprint = fingerprint("execution", projectId.toString(), profileId, name,
                sourceExecutionId == null ? "" : sourceExecutionId.toString());
        var replay = store.findIdempotentEngineeringExecution(projectId, idempotencyKey, fingerprint);
        if (replay.isPresent()) return replay.get();
        return executions.withEngineeringWorkspace(projectId, project -> {
            var repeated = store.findIdempotentEngineeringExecution(projectId, idempotencyKey, fingerprint);
            if (repeated.isPresent()) return repeated.get();
            Execution source = sourceExecutionId == null ? null : acceptedSource(sourceExecutionId, projectId);
            PlanSnapshot snapshot = catalog.snapshot(project, profileId, source);
            if (snapshot.kind() == Kind.PIPELINE && source != null) throw new IllegalArgumentException("A pipeline must not inherit an integration source");
            if (snapshot.kind() != Kind.PIPELINE && source == null) throw new IllegalArgumentException("An integration action requires an accepted pipeline source");
            Instant now = Instant.now();
            UUID id = UUID.randomUUID();
            Session session = new Session(UUID.randomUUID(), projectId, RUNTIME_ID, now);
            ManagedRun run = new ManagedRun(Run.queued(UUID.randomUUID(), session.id(), now), "engineering:" + id, "normal", null);
            Execution proposed = new Execution(id, projectId, session.id(), run.run().id(), profileId, name, snapshot.kind(),
                    source == null ? null : source.id(), source == null ? null : source.latestReview().id(), snapshot,
                    RunState.QUEUED, ExecutionState.QUEUED, null, null, null, now);
            catalog.validate(snapshot);
            return store.createEngineeringExecution(proposed, session, run, idempotencyKey, fingerprint);
        });
    }

    public Execution cancel(UUID id) {
        Execution current = execution(id);
        executions.cancel(current.runId());
        return execution(id);
    }

    /** Accepting a runtime result does not accept a milestone or launch an integration. */
    public Review review(UUID id, ReviewDecision decision, long expectedRevision, String evidenceSha256, String notes) {
        Execution current = execution(id);
        Objects.requireNonNull(decision); sha256(evidenceSha256); text(notes, "review notes", 4096);
        if (expectedRevision < 0) throw new IllegalArgumentException("Review revision must be nonnegative");
        return executions.withEngineeringWorkspace(current.projectId(), ignored -> {
            Execution fresh = execution(id);
            if (decision == ReviewDecision.ACCEPTED) catalog.validateEvidenceSource(fresh);
            return store.reviewEngineeringExecution(id, decision, expectedRevision, evidenceSha256, notes, Instant.now());
        });
    }
    public List<Review> reviews(UUID id, int limit, long offset) {
        execution(id); return store.listEngineeringReviews(id, limit, offset);
    }
    /** Historical, retained data only. A read never launches Git, commands or HTTP requests. */
    public Evidence evidence(UUID id) {
        execution(id); return store.findEngineeringEvidence(id).orElse(null);
    }

    public List<Milestone> milestones(UUID projectId, int limit, long offset) {
        executions.project(projectId); return store.listEngineeringMilestones(projectId, limit, offset);
    }
    public Milestone milestone(UUID id) {
        return store.findEngineeringMilestone(Objects.requireNonNull(id)).orElseThrow(() -> new StoreNotFoundException("Engineering milestone not found"));
    }
    public Milestone createMilestone(UUID projectId, String name, String description) {
        return createMilestone(projectId, name, description, null);
    }
    public Milestone createMilestone(UUID projectId, String name, String description, String idempotencyKey) {
        executions.project(projectId); text(name, "name", 256);
        String selectedDescription = description == null ? "" : description;
        if (selectedDescription.length() > 4096) throw new IllegalArgumentException("Milestone description exceeds 4096 characters");
        String fingerprint = fingerprint("milestone", projectId.toString(), name, selectedDescription);
        var prior = store.findIdempotentEngineeringMilestone(projectId, idempotencyKey, fingerprint);
        if (prior.isPresent()) return prior.get();
        Instant now = Instant.now();
        return store.createEngineeringMilestone(new Milestone(UUID.randomUUID(), projectId, name, selectedDescription, 0,
                MilestoneState.OPEN, null, null, now, now), idempotencyKey, fingerprint);
    }
    public MilestoneAcceptance acceptMilestone(UUID id, UUID executionId, long expectedRevision, String notes) {
        Milestone current = milestone(id);
        if (expectedRevision < 0) throw new IllegalArgumentException("Milestone revision must be nonnegative");
        text(notes, "acceptance notes", 4096);
        return executions.withEngineeringWorkspace(current.projectId(), ignored -> {
            Execution source = acceptedSource(executionId, current.projectId());
            catalog.validateReviewedSource(source);
            return store.acceptEngineeringMilestone(id, executionId, expectedRevision, notes, Instant.now());
        });
    }
    public List<MilestoneAcceptance> milestoneHistory(UUID id, int limit, long offset) {
        milestone(id); return store.listEngineeringMilestoneHistory(id, limit, offset);
    }
    public Reconciliation reconcile(UUID id, boolean confirmedStopped, boolean confirmedTargetReviewed, String notes) {
        execution(id);
        return executions.reconcileEngineering(id, confirmedStopped, confirmedTargetReviewed, notes);
    }
    public List<Reconciliation> reconciliations(UUID id, int limit, long offset) {
        execution(id); return store.listEngineeringReconciliations(id, limit, offset);
    }

    private Execution acceptedSource(UUID id, UUID projectId) {
        Execution source = execution(id);
        if (!source.projectId().equals(projectId) || source.kind() != Kind.PIPELINE || source.runState() != RunState.SUCCEEDED
                || source.latestReview() == null || source.latestReview().decision() != ReviewDecision.ACCEPTED
                || source.evidenceSha256() == null || !source.evidenceSha256().equals(source.latestReview().evidenceSha256())
                || !source.resultSourceSha256().equals(source.latestReview().sourceSha256())) {
            throw new StoreConflictException("Select a successful pipeline in this project with explicit acceptance of its exact evidence");
        }
        return source;
    }

    private static String fingerprint(String... values) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String value : values) {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array()); digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
