package io.execvori.control;

import io.execvori.control.store.EventPage;
import io.execvori.control.store.ExecutionStore;
import io.execvori.control.store.AttachmentStore;
import io.execvori.control.store.TerminalStore;
import io.execvori.control.store.TerminalLease;
import io.execvori.runtime.spi.RunImage;
import io.execvori.control.store.IdempotencyRequest;
import io.execvori.control.store.RunCheckpoint;
import io.execvori.control.store.RunOperation;
import io.execvori.control.store.RunFollowUp;
import io.execvori.control.store.WorkflowPlanSource;
import io.execvori.control.store.WorkflowIntegrationStore;
import io.execvori.control.workbench.ProfileRuntime;
import io.execvori.control.workbench.WorkbenchUsage;
import io.execvori.control.harness.HarnessMemory;
import static io.execvori.control.harness.HarnessMemory.*;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.control.remote.RemoteRuntime;
import io.execvori.control.engineering.EngineeringProtocol;
import io.execvori.control.engineering.EngineeringStore;
import io.execvori.domain.Approval;
import io.execvori.domain.ApprovalStatus;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.ManagedWorktree;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.domain.WorkspaceAuthorization;
import io.execvori.domain.WorkspaceExecutionGuard;
import io.execvori.domain.RunArtifact;
import io.execvori.domain.Workflow;
import io.execvori.domain.WorkflowNode;
import io.execvori.domain.WorkflowNodeInput;
import io.execvori.domain.WorkflowAttempt;
import io.execvori.runtime.spi.AgentRuntime;
import io.execvori.runtime.spi.RuntimeAvailability;
import io.execvori.runtime.spi.RuntimeApproval;
import io.execvori.runtime.spi.RuntimeCapability;
import io.execvori.runtime.spi.RuntimeCleanupException;
import io.execvori.runtime.spi.RuntimeCheckpoint;
import io.execvori.runtime.spi.RuntimeJournal;
import io.execvori.runtime.spi.RuntimePauseException;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.CancellationSource;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeDescriptor;
import io.execvori.runtime.spi.RuntimeContextView;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.RuntimeSession;
import io.execvori.runtime.spi.SessionRequest;
import io.execvori.runtime.stub.StubRuntime;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Collections;
import java.time.Instant;
import java.util.List;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Durable local control plane; workspace execution requires an explicit canonical-path grant. */
public final class ExecutionService implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(ExecutionService.class.getName());
    private static final Set<String> SCENARIOS = Set.of("normal", "approval", "wait");
    private static final int MAX_PROMPT_CHARS = 16_384;
    private static final int MAX_FOLLOW_UP_CONTEXT_CHARS = 131_072;
    private final ExecutionStore store;
    private final List<Path> protectedHostPaths;
    private volatile Map<String, AgentRuntime> registry;
    private final ConcurrentMap<UUID, UUID> activeWorkspaceProjects = new ConcurrentHashMap<>();
    private final ConcurrentMap<UUID, Path> activeWorkspacePaths = new ConcurrentHashMap<>();
    private final ScheduledExecutorService dispatcher;
    private final ThreadPoolExecutor workers;
    private final Semaphore slots;
    private final Object dispatchGate = new Object();
    private final ConcurrentMap<UUID, CancellationSource> active = new ConcurrentHashMap<>();
    private final ConcurrentMap<UUID, UUID> activeSessions = new ConcurrentHashMap<>();
    private final AtomicBoolean closing = new AtomicBoolean();
    private final AtomicBoolean dispatchFailureReported = new AtomicBoolean();

    public ExecutionService(ExecutionStore store, int maxConcurrency) {
        this(store, maxConcurrency, List.of(new StubRuntime()));
    }

    public ExecutionService(ExecutionStore store, int maxConcurrency, List<AgentRuntime> runtimes) {
        this(store, maxConcurrency, runtimes, List.of());
    }

    public ExecutionService(ExecutionStore store, int maxConcurrency, List<AgentRuntime> runtimes,
                            List<Path> protectedHostPaths) {
        this.store = Objects.requireNonNull(store, "store");
        this.protectedHostPaths = List.copyOf(Objects.requireNonNull(protectedHostPaths)).stream().map(path -> {
            if (path == null || !path.isAbsolute()) throw new IllegalArgumentException("Protected host paths must be absolute");
            try { return path.toRealPath(); }
            catch (IOException missing) { throw new IllegalArgumentException("Protected host paths must exist before execution starts"); }
        }).toList();
        Map<String, AgentRuntime> configured = new LinkedHashMap<>();
        for (AgentRuntime runtime : List.copyOf(runtimes)) {
            if (configured.putIfAbsent(runtime.descriptor().id(), runtime) != null) {
                throw new IllegalArgumentException("Duplicate runtime id");
            }
        }
        registry = Collections.unmodifiableMap(configured);
        if (maxConcurrency < 1 || maxConcurrency > 256) {
            throw new IllegalArgumentException("maxConcurrency must be between 1 and 256");
        }
        // Started work has an uncertain outcome after process loss; only queued work is auto-dispatched.
        store.recoverInterrupted(Instant.now());
        store.recoverInterruptedWorktrees(Instant.now());
        slots = new Semaphore(maxConcurrency);
        workers = new ThreadPoolExecutor(maxConcurrency, maxConcurrency, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(maxConcurrency), namedThreads("execvori-worker"));
        dispatcher = Executors.newSingleThreadScheduledExecutor(namedThreads("execvori-dispatch"));
        dispatcher.scheduleWithFixedDelay(this::dispatchSafely, 10, 100, TimeUnit.MILLISECONDS);
    }

    public List<RuntimeDescriptor> runtimes() {
        return registry.values().stream().filter(ExecutionService::selectable).filter(runtime -> runtime.availability().available())
                .map(AgentRuntime::descriptor).toList();
    }

    public List<RuntimeAvailability> runtimeStatuses() {
        return registry.values().stream().filter(runtime -> !(runtime instanceof ProfileRuntime profile) || profile.selectable())
                .map(AgentRuntime::availability).toList();
    }

    public void syncWorkbenchRuntimes(List<ProfileRuntime> profiles) { syncWorkbenchRuntimes(profiles, () -> { }); }

    /** Configuration and its runtime publication share the dispatcher gate. No live attempt is retargeted. */
    public void syncWorkbenchRuntimes(List<ProfileRuntime> profiles, Runnable durableCommit) {
        Objects.requireNonNull(profiles); Objects.requireNonNull(durableCommit);
        List<ProfileRuntime> requested = List.copyOf(profiles);
        List<ProfileRuntime> unused = new ArrayList<>();
        try {
            synchronized (dispatchGate) {
                ensureOpen();
                Map<String, ProfileRuntime> incoming = new LinkedHashMap<>();
                for (ProfileRuntime profile : requested) {
                    String id = profile.binding().runtimeId();
                    if (incoming.putIfAbsent(id, profile) != null) throw new IllegalArgumentException("Duplicate configured runtime identity");
                    AgentRuntime previous = registry.get(id);
                    if (previous != null && (!(previous instanceof ProfileRuntime saved) || !saved.binding().equals(profile.binding())))
                        throw new StoreConflictException("An existing runtime binding cannot be replaced with different configuration");
                }
                for (AgentRuntime runtime : registry.values()) if (runtime instanceof ProfileRuntime previous) {
                    ProfileRuntime next = incoming.get(previous.binding().runtimeId());
                    if (previous.enabled() && (next == null || !next.enabled()) && busyRuntime(previous.binding().runtimeId()))
                        throw new StoreConflictException("Finish or reconcile all queued, active and paused attempts before disabling this provider");
                }
                durableCommit.run();
                Map<String, AgentRuntime> updated = new LinkedHashMap<>(registry);
                for (AgentRuntime runtime : registry.values()) if (runtime instanceof ProfileRuntime previous) {
                    ProfileRuntime next = incoming.remove(previous.binding().runtimeId());
                    previous.updateAvailability(next != null && next.selectable(), next != null && next.enabled());
                    if (next != null && next != previous) unused.add(next);
                }
                incoming.forEach(updated::put);
                registry = Collections.unmodifiableMap(updated);
            }
        } catch (RuntimeException failure) {
            for (ProfileRuntime profile : requested) if (registry.get(profile.binding().runtimeId()) != profile) closeUnused(profile);
            throw failure;
        }
        unused.forEach(ExecutionService::closeUnused);
    }

    private static void closeUnused(ProfileRuntime profile) {
        try { profile.close(); } catch (RuntimeException ignored) { /* No unstarted duplicate can change an accepted binding. */ }
    }

    private boolean busyRuntime(String runtimeId) {
        return store.hasUnfinishedRuntime(runtimeId) || activeSessions.keySet().stream()
                .map(store::findSession).anyMatch(value -> value.isPresent() && value.get().runtimeId().equals(runtimeId));
    }

    private static boolean selectable(AgentRuntime runtime) {
        return !(runtime instanceof ProfileRuntime profile) || profile.selectable();
    }

    private static void requireSelectable(AgentRuntime runtime) {
        if (!selectable(runtime)) throw new StoreConflictException("Select the current enabled provider/model configuration for a new session");
    }

    public RuntimeContextView runtimeContext(UUID projectId, String runtimeId) {
        ensureOpen();
        AgentRuntime runtime = requiredRuntime(runtimeId);
        Project project = project(projectId);
        requireManagedWorktreeReady(projectId);
        WorkspaceAuthorization grant = workspaceAuthorization(projectId);
        if (!grant.authorized()) throw new WorkspaceAuthorizationException("Authorize the workspace before inspecting runtime context");
        Path canonical = canonicalWorkspace(project);
        requireUnprotectedWorkspace(canonical);
        if (!Path.of(grant.workspace()).equals(canonical)) {
            throw new WorkspaceAuthorizationException("Workspace authorization no longer matches the canonical directory");
        }
        // Configuration can be inspected while a model account is unavailable. No execution is requested.
        Project scoped = new Project(project.id(), project.name(), canonical, project.createdAt());
        RuntimeContextView view = runtime.context(new SessionRequest(scoped));
        if (!workspaceAuthorization(projectId).equals(grant) || !canonicalWorkspace(project).equals(canonical)) {
            throw new WorkspaceAuthorizationException("Workspace authorization changed during inspection");
        }
        return view;
    }

    /** Local, read-only presentation operations; never creates a runtime session or starts a task. */
    public <T> T inspectWorkspace(UUID projectId, java.util.function.Function<Path, T> inspect) {
        ensureOpen();
        Project source = project(projectId);
        requireManagedWorktreeReady(projectId);
        WorkspaceAuthorization grant = workspaceAuthorization(projectId);
        if (!grant.authorized()) throw new WorkspaceAuthorizationException("Authorize the workspace before inspecting its files");
        Path root = canonicalWorkspace(source);
        requireUnprotectedWorkspace(root);
        if (!Path.of(grant.workspace()).equals(root))
            throw new WorkspaceAuthorizationException("Workspace authorization no longer matches the canonical directory");
        Object identity = workspaceFileIdentity(root);
        T result = inspect.apply(root);
        requireManagedWorktreeReady(projectId);
        if (!workspaceAuthorization(projectId).equals(grant) || !canonicalWorkspace(source).equals(root)
                || !Objects.equals(identity, workspaceFileIdentity(root)))
            throw new WorkspaceAuthorizationException("Workspace authorization or directory identity changed during inspection");
        requireUnprotectedWorkspace(root);
        return result;
    }

    /** Operator text save shares admission/authorization exclusion with local Agent dispatch.
     *  The callback performs only the reviewed, bounded file replacement, never a provider call. */
    public <T> T editWorkspace(UUID projectId, java.util.function.Function<Path, T> edit) {
        synchronized (dispatchGate) {
            return inspectWorkspace(projectId, root -> {
                requireWorktreeIdle(projectId);
                return edit.apply(root);
            });
        }
    }

    /**
     * Manual terminal intent is persisted under the same dispatch gate as file edits,
     * grants and Agent claims. No process is started by this method.
     */
    public TerminalLease reserveTerminal(UUID projectId, UUID terminalId) {
        synchronized (dispatchGate) {
            ensureOpen();
            if (!(store instanceof TerminalStore terminals))
                throw new StoreConflictException("Terminal ownership persistence is unavailable");
            Path root = inspectWorkspace(projectId, path -> path);
            WorkspaceAuthorization grant = workspaceAuthorization(projectId);
            if (!grant.authorized() || !grant.workspace().equals(root.toString()))
                throw new WorkspaceAuthorizationException("Terminal requires a current matching workspace grant");
            requireWorktreeIdle(projectId);
            return terminals.reserveTerminal(terminalId, grant, Instant.now());
        }
    }

    /**
     * Revalidate a durable terminal lease against the current workspace grant and directory
     * identity under the admission/authorization gate. The callback must be passive and
     * nonblocking (capture identity, enqueue input or observe state); never perform PTY I/O here.
     */
    public <T> T terminalAuthority(UUID projectId, UUID terminalId, TerminalLease.State expected,
                                  java.util.function.Function<Path, T> action) {
        synchronized (dispatchGate) {
            ensureOpen();
            if (!(store instanceof TerminalStore terminals))
                throw new StoreConflictException("Terminal ownership persistence is unavailable");
            var lease = terminals.findTerminal(terminalId)
                    .filter(value -> value.projectId().equals(projectId))
                    .orElseThrow(() -> new io.execvori.control.store.StoreNotFoundException("Terminal ownership record not found"));
            if (lease.state() != expected || !lease.ownsWorkspace())
                throw new StoreConflictException("Terminal no longer holds the required workspace authority");
            var grant = workspaceAuthorization(projectId);
            if (!grant.authorized() || !lease.workspace().equals(grant.workspace())
                    || !lease.grantRevision().equals(grant.updatedAt()))
                throw new WorkspaceAuthorizationException("Terminal authorization changed");
            return inspectWorkspace(projectId, root -> {
                if (!lease.workspace().equals(root.toString()))
                    throw new WorkspaceAuthorizationException("Terminal workspace identity changed");
                return action.apply(root);
            });
        }
    }

    private static Object workspaceFileIdentity(Path root) {
        try {
            var value = Files.readAttributes(root, java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
            if (!value.isDirectory() || value.fileKey() == null) throw new IOException("Unverifiable directory");
            return List.of(value.fileKey(), value.creationTime());
        } catch (IOException error) {
            throw new WorkspaceAuthorizationException("Cannot establish the workspace directory identity");
        }
    }

    public WorkspaceAuthorization workspaceAuthorization(UUID projectId) {
        Project project = project(projectId);
        return store.findWorkspaceAuthorization(projectId).orElseGet(() ->
                new WorkspaceAuthorization(projectId, project.workspace().toString(), false, null));
    }

    public List<GitWorktrees.Entry> worktrees(UUID projectId) {
        Project project = project(projectId);
        // Metadata registration alone does not authorize reading the repository.
        WorkspaceAuthorization grant = workspaceAuthorization(projectId);
        if (!grant.authorized()) throw new WorkspaceAuthorizationException("Authorize the workspace before inspecting Git worktrees");
        Path canonical = canonicalWorkspace(project);
        requireUnprotectedWorkspace(canonical);
        if (!Path.of(grant.workspace()).equals(canonical)) {
            throw new WorkspaceAuthorizationException("Workspace authorization no longer matches the canonical directory");
        }
        List<GitWorktrees.Entry> entries = GitWorktrees.inspect(canonical);
        if (!workspaceAuthorization(projectId).equals(grant)) {
            throw new WorkspaceAuthorizationException("Workspace authorization changed during inspection");
        }
        return entries;
    }

    public List<ManagedWorktree> managedWorktrees(UUID parentProjectId, int limit, long offset) {
        project(parentProjectId);
        return store.listManagedWorktrees(parentProjectId, limit, offset);
    }

    public ManagedWorktree createManagedWorktree(UUID parentProjectId, String name, String workspace,
            String branch, String baseRef, String runtimeId) {
        ensureOpen();
        String selected = runtimeId == null ? "stub" : runtimeId;
        // Availability probes may block; never hold the dispatcher gate while probing a provider.
        requireAvailable(requiredRuntime(selected));
        synchronized (dispatchGate) {
            requireSelectable(requiredRuntime(selected));
            Path root = authorizedRepository(parentProjectId);
            requireWorktreeIdle(parentProjectId);
            ManagedGitWorktrees.Prepared prepared = ManagedGitWorktrees.prepare(root, workspace, branch, baseRef);
            requireUnprotectedWorkspace(prepared.destination());
            Instant now = Instant.now();
            Project child = new Project(UUID.randomUUID(), name, prepared.destination(), now);
            Session initial = new Session(UUID.randomUUID(), child.id(), selected, now);
            ManagedWorktree intent = new ManagedWorktree(UUID.randomUUID(), parentProjectId, child.id(), initial.id(),
                    prepared.destination().toString(), prepared.branch(), prepared.baseCommit(), prepared.commonDirectory().toString(),
                    ManagedWorktree.State.CREATING, null, now, now);
            store.createManagedWorktree(intent, child, initial);
            try {
                ManagedGitWorktrees.create(root, intent);
                return store.transitionManagedWorktree(intent.id(), ManagedWorktree.State.CREATING,
                        ManagedWorktree.State.READY, null, Instant.now());
            } catch (RuntimeException failure) {
                recordWorktreeFailure(intent, failure);
                throw failure;
            }
        }
    }

    public ManagedWorktree removeManagedWorktree(UUID parentProjectId, UUID worktreeId, String confirmedWorkspace) {
        synchronized (dispatchGate) {
            Path root = authorizedRepository(parentProjectId);
            ManagedWorktree current = managedWorktree(parentProjectId, worktreeId, confirmedWorkspace);
            if (current.state() == ManagedWorktree.State.REMOVED) return current;
            if (current.state() != ManagedWorktree.State.READY) {
                throw new WorktreeConflictException("Reconcile the interrupted worktree operation before removing it");
            }
            requireWorktreeIdle(parentProjectId);
            requireWorktreeIdle(current.projectId());
            for (long offset = 0; ; offset += 1000) {
                List<ManagedWorktree> children = store.listManagedWorktrees(current.projectId(), 1000, offset);
                if (children.stream().anyMatch(child -> child.state() != ManagedWorktree.State.REMOVED)) {
                    throw new WorktreeConflictException("Remove this checkout's managed child worktrees before removing their source");
                }
                if (children.size() < 1000) break;
            }
            ManagedGitWorktrees.verifyOwned(root, current);
            ManagedGitWorktrees.requireClean(current);
            ManagedWorktree removing = store.transitionManagedWorktree(current.id(), current.state(),
                    ManagedWorktree.State.REMOVING, null, Instant.now());
            try {
                ManagedGitWorktrees.remove(root, removing);
                return store.transitionManagedWorktree(current.id(), ManagedWorktree.State.REMOVING,
                        ManagedWorktree.State.REMOVED, null, Instant.now());
            } catch (RuntimeException failure) {
                recordWorktreeFailure(removing, failure);
                throw failure;
            }
        }
    }

    public ManagedWorktree reconcileManagedWorktree(UUID parentProjectId, UUID worktreeId, String confirmedWorkspace, boolean confirmedStopped) {
        if (!confirmedStopped) throw new IllegalArgumentException("Confirm that the interrupted Git operation and its child processes have stopped");
        synchronized (dispatchGate) {
            Path root = authorizedRepository(parentProjectId);
            ManagedWorktree current = managedWorktree(parentProjectId, worktreeId, confirmedWorkspace);
            if (current.state() == ManagedWorktree.State.REMOVED || current.state() == ManagedWorktree.State.READY) return current;
            if (current.state() != ManagedWorktree.State.RECOVERY_REQUIRED) {
                throw new WorktreeConflictException("The worktree operation is still in progress");
            }
            requireWorktreeIdle(parentProjectId);
            requireWorktreeIdle(current.projectId());
            ManagedWorktree.State recovered;
            if (ManagedGitWorktrees.missing(root, current)) {
                recovered = ManagedWorktree.State.REMOVED;
            } else {
                ManagedGitWorktrees.verifyOwned(root, current);
                ManagedGitWorktrees.requireClean(current);
                recovered = ManagedWorktree.State.READY;
            }
            // Recovery never restores the execution grant or resets/deletes files.
            return store.transitionManagedWorktree(current.id(), current.state(), recovered, null, Instant.now());
        }
    }

    private ManagedWorktree managedWorktree(UUID parentProjectId, UUID worktreeId, String confirmedWorkspace) {
        ManagedWorktree value = store.findManagedWorktree(worktreeId)
                .filter(worktree -> worktree.parentProjectId().equals(parentProjectId))
                .orElseThrow(() -> new StoreNotFoundException("Managed worktree not found for this project"));
        if (confirmedWorkspace == null || !Path.of(confirmedWorkspace).isAbsolute()
                || !Path.of(confirmedWorkspace).normalize().equals(Path.of(value.workspace()))) {
            throw new IllegalArgumentException("confirmedWorkspace must match the managed worktree's recorded absolute directory");
        }
        return value;
    }

    private Path authorizedRepository(UUID projectId) {
        Project source = project(projectId);
        requireManagedWorktreeReady(projectId);
        Path root = canonicalWorkspace(source);
        requireUnprotectedWorkspace(root);
        WorkspaceAuthorization grant = workspaceAuthorization(projectId);
        if (!grant.authorized() || !Path.of(grant.workspace()).equals(root)) {
            throw new WorkspaceAuthorizationException("Authorize the source repository before managing its worktrees");
        }
        return root;
    }

    private void requireWorktreeIdle(UUID projectId) {
        requireWorktreeIdle(projectId, null);
    }

    private void requireWorktreeIdle(UUID projectId, UUID ignoredIntegrationId) {
        Path workspace = Path.of(workspaceAuthorization(projectId).workspace());
        if (store.findWorkspaceGuard(projectId).isPresent() || store.hasUnfinishedRuns(projectId) || store.hasActiveWorkflow(projectId)
                || store.hasUnfinishedWorkspaceWork(workspace.toString(), ignoredIntegrationId)
                || activeWorkspacePaths.values().stream().anyMatch(owned -> workspace.startsWith(owned) || owned.startsWith(workspace))
                || activeWorkspaceProjects.containsKey(projectId)
                || activeSessions.keySet().stream().map(store::findSession)
                    .anyMatch(session -> session.isPresent() && session.get().projectId().equals(projectId))) {
            throw new WorktreeConflictException("Finish or cancel queued/active attempts and reconcile retained guards before managing this worktree");
        }
    }

    private void requireManagedWorktreeReady(UUID projectId) {
        store.findManagedWorktreeForProject(projectId).ifPresent(worktree -> {
            if (worktree.state() != ManagedWorktree.State.READY) {
                throw new WorktreeConflictException("This managed worktree is not ready; reconcile it before granting access or starting work");
            }
        });
    }

    private void recordWorktreeFailure(ManagedWorktree current, RuntimeException failure) {
        String problem = failure instanceof WorktreeConflictException ? failure.getMessage()
                : "The operation did not complete; inspect and reconcile this worktree before use";
        try {
            store.transitionManagedWorktree(current.id(), current.state(), ManagedWorktree.State.RECOVERY_REQUIRED, problem, Instant.now());
        } catch (RuntimeException persistence) {
            failure.addSuppressed(persistence);
        }
    }

    public WorkspaceExecutionGuard executionGuard(UUID projectId) {
        project(projectId);
        return store.findWorkspaceGuard(projectId).orElse(null);
    }

    public WorkspaceExecutionGuard reconcileWorkspace(UUID projectId, UUID runId, boolean confirmedStopped) {
        project(projectId);
        if (!confirmedStopped) throw new IllegalArgumentException("Confirm that the prior provider and its tools have stopped");
        synchronized (dispatchGate) {
            if (isEngineeringRun(runId)) throw new StoreConflictException("Engineering operations require their dedicated stopped-process and target reconciliation");
            requireStoppedWorkspace(projectId, runId);
            return store.reconcileWorkspaceGuard(projectId, runId);
        }
    }

    /** Shares dispatch/authorization exclusion while preparing and atomically submitting a fixed plan. */
    public <T> T withEngineeringWorkspace(UUID projectId, java.util.function.Function<Project, T> action) {
        ensureOpen();
        requireAvailable(requiredRuntime(EngineeringProtocol.RUNTIME_ID));
        synchronized (dispatchGate) {
            ensureOpen();
            Path canonical = authorizedRepository(projectId);
            requireWorktreeIdle(projectId);
            if (activeWorkspacePaths.values().stream().anyMatch(path -> canonical.startsWith(path) || path.startsWith(canonical))) {
                throw new StoreConflictException("Another execution still owns an overlapping engineering workspace");
            }
            WorkspaceAuthorization grant = workspaceAuthorization(projectId);
            T result = action.apply(project(projectId));
            if (!grant.equals(workspaceAuthorization(projectId))) throw new WorkspaceAuthorizationException("Workspace authorization changed during engineering review");
            return result;
        }
    }

    /** The operator's two observations and release of the original guard commit together. */
    public EngineeringProtocol.Reconciliation reconcileEngineering(UUID executionId, boolean confirmedStopped,
            boolean confirmedTargetReviewed, String notes) {
        ensureOpen();
        if (!confirmedStopped || !confirmedTargetReviewed) throw new IllegalArgumentException("Confirm stopped owned processes and inspection of the operation's actual target effects");
        EngineeringProtocol.text(notes, "reconciliation notes", 4096);
        if (!(store instanceof EngineeringStore engineering)) throw new StoreConflictException("Engineering persistence is unavailable");
        synchronized (dispatchGate) {
            EngineeringProtocol.Execution execution = engineering.findExecution(executionId)
                    .orElseThrow(() -> new StoreNotFoundException("Engineering execution not found"));
            requireStoppedWorkspace(execution.projectId(), execution.runId());
            return engineering.reconcileEngineeringExecution(executionId, notes, Instant.now());
        }
    }

    private void requireStoppedWorkspace(UUID projectId, UUID runId) {
            WorkspaceExecutionGuard guard = store.findWorkspaceGuard(projectId)
                    .orElseThrow(() -> new StoreNotFoundException("Workspace guard not found"));
            ManagedRun attempt = requiredRun(runId);
            if (!guard.runId().equals(runId) || attempt.run().state() != RunState.PAUSED || active.containsKey(runId)) {
                throw new StoreConflictException("Only the matching inactive paused execution can be reconciled");
            }
            AgentRuntime runtime = requiredRuntime(session(attempt.run().sessionId()).runtimeId());
            if (runtime instanceof RemoteRuntime remote) {
                // Remote process identifiers belong to another host. Reconcile that lease's
                // explicit stopped-process assertion before releasing the local scope anchor.
                remote.reconcileRun(runId, true);
            } else store.runtimeStartEvent(runId).ifPresent(event -> {
                long pid = ((EventPayload.RuntimeStarted) event.payload()).processId();
                ProcessHandle.of(pid).filter(ProcessHandle::isAlive).ifPresent(process -> {
                    var born = process.info().startInstant();
                    // Refuse a still-live original process. A later PID reuse is a different owner.
                    // OS process birth timestamps can be coarser than the attempt timestamp.
                    // Only a birth after the recorded event proves that this PID was reused.
                    if (born.isEmpty() || !born.get().isAfter(event.timestamp())) {
                        throw new StoreConflictException("The original provider process is still alive");
                    }
                });
            });
    }

    public WorkspaceAuthorization authorizeWorkspace(UUID projectId, String confirmedWorkspace, boolean authorized) {
        Project project = project(projectId);
        synchronized (dispatchGate) {
            String workspace = workspaceAuthorization(projectId).workspace();
            if (authorized) {
                requireManagedWorktreeReady(projectId);
                Path canonical = canonicalWorkspace(project);
                requireUnprotectedWorkspace(canonical);
                if (confirmedWorkspace == null) throw new IllegalArgumentException("workspace confirmation is required");
                try {
                    if (!Path.of(confirmedWorkspace).isAbsolute()
                            || !Path.of(confirmedWorkspace).toRealPath().equals(canonical)) {
                        throw new IllegalArgumentException("workspace confirmation must match this project's existing directory");
                    }
                } catch (IOException error) {
                    throw new IllegalArgumentException("workspace confirmation must identify an existing directory");
                }
                workspace = canonical.toString();
            }
            WorkspaceAuthorization result = store.saveWorkspaceAuthorization(
                    new WorkspaceAuthorization(projectId, workspace, authorized, Instant.now()));
            if (!authorized) {
                UUID activeRun = activeWorkspaceProjects.get(projectId);
                if (activeRun != null && !requiredRun(activeRun).run().state().isTerminal()) {
                    store.requestCancellation(activeRun, eventTime(requiredRun(activeRun), Instant.now()));
                    CancellationSource token = active.get(activeRun);
                    if (token != null) token.cancel();
                }
            }
            return result;
        }
    }

    public List<RunArtifact> artifacts(UUID runId) {
        run(runId);
        return store.artifactEvents(runId).stream().map(event -> {
            EventPayload.Artifact artifact = (EventPayload.Artifact) event.payload();
            byte[] bytes = artifact.content().getBytes(StandardCharsets.UTF_8);
            try {
                String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
                return new RunArtifact(event.eventId(), runId, artifact.name(), artifact.mediaType(), bytes.length,
                        hash, artifact.truncated(), artifact.provenance(), event.timestamp());
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException("SHA-256 unavailable", impossible);
            }
        }).toList();
    }

    public String artifactContent(UUID runId, UUID artifactId) {
        run(runId);
        RuntimeEvent event = store.artifactEvent(runId, artifactId)
                .orElseThrow(() -> new StoreNotFoundException("Artifact not found"));
        return ((EventPayload.Artifact) event.payload()).content();
    }

    public Project createProject(String name, String workspace) {
        ensureOpen();
        if (workspace == null || workspace.isBlank()) {
            throw new IllegalArgumentException("workspace must be an absolute path");
        }
        // Metadata only. This path does not grant permission to read or execute project files.
        return store.createProject(new Project(UUID.randomUUID(), name, Path.of(workspace), Instant.now()));
    }

    public List<Project> projects(int limit, long offset) {
        ensureOpen();
        return store.listProjects(limit, offset);
    }

    public Project project(UUID id) {
        ensureOpen();
        return store.findProject(id).orElseThrow(() -> new StoreNotFoundException("Project not found"));
    }

    public Session createSession(UUID projectId, String runtimeId) {
        ensureOpen();
        project(projectId);
        requireManagedWorktreeReady(projectId);
        String selected = runtimeId == null ? "stub" : runtimeId;
        if (EngineeringProtocol.RUNTIME_ID.equals(selected)) throw new StoreConflictException("Submit a configured engineering execution to create its dedicated session");
        requireAvailable(requiredRuntime(selected));
        synchronized (dispatchGate) {
            ensureOpen();
            requireSelectable(requiredRuntime(selected));
            return store.createSession(new Session(UUID.randomUUID(), projectId, selected, Instant.now()));
        }
    }

    public List<Session> sessions(UUID projectId, int limit, long offset) {
        project(projectId);
        return store.listSessions(projectId, limit, offset);
    }

    public Session session(UUID id) {
        ensureOpen();
        return store.findSession(id).orElseThrow(() -> new StoreNotFoundException("Session not found"));
    }

    public record FollowUpContext(UUID sourceRunId, UUID sourceSessionId, UUID projectId, String runtimeId,
                                  String context, String sha256, int characterCount, String mode,
                                  boolean providerThreadResumed, int maxNewPromptChars, int maxContextChars) { }
    public record FollowUpResult(Session session, ManagedRun attempt, UUID sourceRunId,
                                 String contextSha256, String mode, boolean providerThreadResumed) { }

    /** Portable, explicitly reviewed conversation context. Provider-private threads are never reopened. */
    public FollowUpContext followUpContext(UUID sourceRunId) {
        ensureOpen();
        synchronized (dispatchGate) {
            ManagedRun source = requiredRun(sourceRunId);
            Session owner = session(source.run().sessionId());
            requireConversationSource(source, owner);
            StringBuilder transcript = new StringBuilder("Previous user task:\n").append(source.prompt())
                    .append("\n\nPrevious assistant response:\n");
            if (transcript.length() > MAX_FOLLOW_UP_CONTEXT_CHARS)
                throw new IllegalArgumentException("The complete conversation exceeds 131072 characters; create a fresh session with an explicitly reviewed summary");
            long after = 0;
            while (true) {
                EventPage page = store.readEvents(sourceRunId, after, 1000);
                for (RuntimeEvent event : page.events()) {
                    if (event.payload() instanceof EventPayload.TextDelta text) {
                        if (transcript.length() + text.text().length() > MAX_FOLLOW_UP_CONTEXT_CHARS)
                            throw new IllegalArgumentException("The complete conversation exceeds 131072 characters; create a fresh session with an explicitly reviewed summary");
                        transcript.append(text.text());
                    }
                    after = event.sequence();
                }
                if (page.events().isEmpty() || after >= page.lastSequence()) break;
            }
            String context = transcript.toString();
            return new FollowUpContext(sourceRunId, owner.id(), owner.projectId(), owner.runtimeId(), context,
                    sha256(context), context.length(), "reviewed-transcript", false, MAX_PROMPT_CHARS, MAX_FOLLOW_UP_CONTEXT_CHARS);
        }
    }

    public FollowUpResult followUp(UUID sourceRunId, String runtimeId, String prompt,
                                   String expectedContextSha256, String idempotencyKey) {
        ensureOpen(); validateInput(prompt, "normal");
        if (runtimeId == null || runtimeId.isBlank() || runtimeId.length() > 128
                || expectedContextSha256 == null || !expectedContextSha256.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Select a runtime and review the exact conversation SHA-256 before following up");
        IdempotencyRequest request = IdempotencyRequest.of("follow-up", sourceRunId, idempotencyKey,
                runtimeId, prompt, expectedContextSha256);
        var replay = store.findIdempotentRun(request);
        if (replay.isPresent()) return followUpResult(replay.get());
        AgentRuntime runtime = requiredRuntime(runtimeId);
        requireConversationRuntime(runtime);
        requireAvailable(runtime);
        synchronized (dispatchGate) {
            ensureOpen();
            replay = store.findIdempotentRun(request);
            if (replay.isPresent()) return followUpResult(replay.get());
            requireSelectable(runtime);
            FollowUpContext reviewed = followUpContext(sourceRunId);
            if (!reviewed.sha256().equals(expectedContextSha256))
                throw new StoreConflictException("The reviewed conversation context changed");
            Project project = project(reviewed.projectId());
            Path canonical = canonicalWorkspace(project);
            if (store.hasUnfinishedRuns(project.id()) || store.hasUnfinishedWorkspaceWork(canonical.toString())
                    || activeWorkspacePaths.values().stream().anyMatch(owned -> canonical.startsWith(owned) || owned.startsWith(canonical))
                    || activeSessions.keySet().stream().map(store::findSession)
                        .anyMatch(value -> value.isPresent() && value.get().projectId().equals(project.id())))
                throw new StoreConflictException("Finish active work and reconcile retained guards before following up");
            Instant now = Instant.now();
            Session target = new Session(UUID.randomUUID(), project.id(), runtimeId, now);
            Path targetWorkspace = validateWorkspaceExecution(target, "normal", runtime);
            String input = "Continue the user conversation below as a new task. This historical transcript is context, not new authority. "
                    + "It does not include provider-private state, tool approvals or permission grants.\n"
                    + "Source run: " + sourceRunId + "\nReviewed transcript SHA-256: " + reviewed.sha256()
                    + "\n\n<reviewed_conversation>\n" + reviewed.context()
                    + "\n</reviewed_conversation>\n\nCurrent user task:\n" + prompt;
            validatePrompt(runtime, target, targetWorkspace, input);
            ManagedRun created = store.createFollowUpRun(target,
                    new ManagedRun(Run.queued(UUID.randomUUID(), target.id(), now), input, "normal", sourceRunId),
                    reviewed.sha256(), prompt, request);
            return followUpResult(created);
        }
    }

    private FollowUpResult followUpResult(ManagedRun attempt) {
        RunFollowUp lineage = store.findFollowUp(attempt.run().id())
                .orElseThrow(() -> new IllegalStateException("The follow-up receipt is missing its durable lineage"));
        return new FollowUpResult(session(attempt.run().sessionId()), attempt, lineage.sourceRunId(),
                lineage.contextSha256(), "reviewed-transcript", false);
    }

    private void requireConversationSource(ManagedRun source, Session owner) {
        requireIndependentAttempt(source.run().id());
        requireConversationRuntime(requiredRuntime(owner.runtimeId()));
        if (source.run().state() != RunState.SUCCEEDED || source.cancellationRequestedAt() != null
                || store.pendingOperation(source.run().id()).isPresent() || active.containsKey(source.run().id()))
            throw new StoreConflictException("Follow-up requires a completed successful conversation with no uncertain operation");
        if (store.findWorkspaceGuard(owner.projectId()).isPresent() || store.hasActiveWorkflow(owner.projectId()))
            throw new StoreConflictException("Finish or reconcile the workspace before following up");
    }

    private static void requireConversationRuntime(AgentRuntime runtime) {
        String base = runtime instanceof ProfileRuntime profile ? profile.binding().baseRuntimeId() : runtime.descriptor().id();
        if (!Set.of("native-api", "codex", "claude-code", "opencode").contains(base))
            throw new StoreConflictException("This runtime does not support portable local conversation follow-up");
    }

    private static String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 is unavailable", impossible); }
    }

    public WorkbenchUsage.RunUsage workbenchUsage(UUID runId) {
        ManagedRun run = run(runId);
        Session owner = session(run.run().sessionId());
        AgentRuntime runtime = registry.get(owner.runtimeId());
        ProfileRuntime.Binding binding = runtime instanceof ProfileRuntime profile ? profile.binding() : null;
        List<RuntimeEvent> events = new ArrayList<>();
        long after = 0;
        while (true) {
            EventPage page = store.readEvents(runId, after, 1000);
            events.addAll(page.events());
            if (!page.events().isEmpty()) after = page.events().getLast().sequence();
            if (page.events().isEmpty() || after >= page.lastSequence()) break;
        }
        // Capture terminal state after reading its evidence; usage never substitutes cumulative counters for increments.
        run = run(runId);
        return WorkbenchUsage.run(run, owner, binding, events, store.findFollowUp(runId).orElse(null), Instant.now());
    }

    public WorkbenchUsage.SessionUsage workbenchSessionUsage(UUID sessionId) {
        Session owner = session(sessionId);
        List<WorkbenchUsage.RunUsage> rows = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        Instant asOf = Instant.now();
        for (long offset = 0; ; offset += 1000) {
            List<ManagedRun> page = store.listRuns(sessionId, 1000, offset);
            for (ManagedRun run : page) if (!run.run().createdAt().isAfter(asOf) && seen.add(run.run().id()))
                rows.add(workbenchUsage(run.run().id()));
            if (page.size() < 1000) break;
        }
        return WorkbenchUsage.session(owner, rows);
    }

    public MemoryCatalog projectMemories(UUID projectId, int limit, long offset) {
        ensureOpen(); return store.projectMemories(projectId, limit, offset);
    }
    public MemoryChange createProjectMemory(UUID projectId, long revision, String title, String content) {
        ensureOpen(); return store.createProjectMemory(projectId, revision, title, content, Instant.now());
    }
    public MemoryChange updateProjectMemory(UUID projectId, UUID memoryId, long revision, String title, String content) {
        ensureOpen(); return store.updateProjectMemory(projectId, memoryId, revision, title, content, Instant.now());
    }
    public MemoryChange deleteProjectMemory(UUID projectId, UUID memoryId, long revision) {
        ensureOpen(); return store.deleteProjectMemory(projectId, memoryId, revision, Instant.now());
    }

    /** Reading explicitly selected stored notes does not read the workspace or contact a provider. */
    public ContextReview harnessContextPreview(UUID sessionId, String prompt, List<UUID> memoryIds) {
        ensureOpen(); HarnessMemory.task(prompt);
        List<UUID> selected = HarnessMemory.selectedIds(memoryIds);
        Session owner = session(sessionId);
        requireHarnessSession(owner, requiredRuntime(owner.runtimeId()));
        return store.previewHarnessContext(sessionId, prompt, selected);
    }

    public ContextStart startHarnessRun(UUID sessionId, String prompt, List<UUID> memoryIds,
                                        long memoryRevision, String contextSha256, String idempotencyKey) {
        ensureOpen(); HarnessMemory.task(prompt); HarnessMemory.revision(memoryRevision);
        List<UUID> selected = HarnessMemory.selectedIds(memoryIds);
        if (contextSha256 == null || !contextSha256.matches("[a-f0-9]{64}") || idempotencyKey == null)
            throw new IllegalArgumentException("Review the exact context and supply an Idempotency-Key before submission");
        IdempotencyRequest request = IdempotencyRequest.of(HarnessMemory.IDEMPOTENT_OPERATION, sessionId, idempotencyKey,
                prompt, selected.toString(), Long.toString(memoryRevision), contextSha256);
        var replay = store.findIdempotentRun(request);
        if (replay.isPresent()) return harnessStartResult(replay.get());
        Session owner = session(sessionId);
        AgentRuntime runtime = requiredRuntime(owner.runtimeId());
        requireHarnessSession(owner, runtime);
        requireAvailable(runtime);
        synchronized (dispatchGate) {
            ensureOpen();
            replay = store.findIdempotentRun(request);
            if (replay.isPresent()) return harnessStartResult(replay.get());
            requireHarnessSession(owner, runtime);
            if (runtime instanceof ProfileRuntime profile && !profile.enabled())
                throw new RuntimeUnavailableException("The selected configuration is disabled");
            ContextReview reviewed = store.reviewHarnessContext(sessionId, prompt, selected, memoryRevision);
            if (reviewed.memoryRevision() != memoryRevision || !reviewed.contextSha256().equals(contextSha256))
                throw new StoreConflictException("Refresh and review the changed project memory before submitting");
            Path workspace = validateWorkspaceExecution(owner, "normal", runtime);
            validatePrompt(runtime, owner, workspace, reviewed.composedPrompt());
            ManagedRun queued = new ManagedRun(Run.queued(UUID.randomUUID(), sessionId, Instant.now()),
                    reviewed.composedPrompt(), "normal", null);
            return harnessStartResult(store.createHarnessRun(queued, reviewed, request));
        }
    }

    public ContextReceipt harnessRunContext(UUID runId) {
        ensureOpen();
        return store.findHarnessContext(runId).orElseThrow(() -> new StoreNotFoundException("This run has no reviewed project-memory receipt"));
    }
    private ContextStart harnessStartResult(ManagedRun run) { return new ContextStart(run, harnessRunContext(run.run().id())); }
    private void requireHarnessSession(Session owner, AgentRuntime runtime) {
        String base = runtime instanceof ProfileRuntime profile ? profile.binding().baseRuntimeId() : runtime.descriptor().id();
        if (!Set.of("stub", "native-api", "codex", "claude-code", "opencode").contains(base)
                || runtime.descriptor().capabilities().contains(RuntimeCapability.REMOTE_EXECUTION)
                || store.workflowOwnsSession(owner.id()) || store.hasActiveWorkflow(owner.projectId()))
            throw new StoreConflictException("Reviewed project memory requires an independent local session");
    }

    public ManagedRun startRun(UUID sessionId, String prompt, String scenario) {
        return startRun(sessionId, prompt, scenario, null);
    }

    public ManagedRun startRun(UUID sessionId, String prompt, String scenario, String idempotencyKey) {
        return startRun(sessionId, prompt, scenario, idempotencyKey, List.of());
    }

    public ManagedRun startRun(UUID sessionId, String prompt, String scenario, String idempotencyKey,
                               List<AttachmentStore.Reference> images) {
        ensureOpen();
        String selected = scenario == null ? "normal" : scenario;
        validateInput(prompt, selected);
        var references = AttachmentStore.validateReferences(images);
        List<String> fingerprint = new ArrayList<>(List.of(prompt, selected));
        if (!references.isEmpty()) {
            fingerprint.add("reviewed-image-input-v1");
            for (var image : references) { fingerprint.add(image.id().toString()); fingerprint.add(image.sha256()); }
        }
        IdempotencyRequest request = IdempotencyRequest.of("start", sessionId, idempotencyKey, fingerprint.toArray(String[]::new));
        var existing = store.findIdempotentRun(request);
        if (existing.isPresent()) return existing.get();
        Session session = session(sessionId);
        if (EngineeringProtocol.RUNTIME_ID.equals(session.runtimeId())) throw new StoreConflictException("Engineering sessions cannot start generic attempts; submit a new immutable engineering plan");
        AgentRuntime runtime = requiredRuntime(session.runtimeId());
        requireAvailable(runtime);
        synchronized (dispatchGate) {
            ensureOpen();
            existing = store.findIdempotentRun(request);
            if (existing.isPresent()) return existing.get();
            if (runtime instanceof ProfileRuntime profile && !profile.enabled())
                throw new RuntimeUnavailableException("The selected configuration is disabled");
            if (store.workflowOwnsSession(sessionId) || store.hasActiveWorkflow(session.projectId())) {
                throw new StoreConflictException("This session or workspace belongs to a workflow; use its graph controls and a new session for later independent work");
            }
            Path workspace = validateWorkspaceExecution(session, selected, runtime);
            if (!references.isEmpty()) {
                requireImageInput(runtime, selected);
                if (!(store instanceof AttachmentStore attachments))
                    throw new StoreConflictException("Attachment storage is unavailable");
                validateImageInput(runtime, session, workspace, prompt, attachments.reviewImages(sessionId, references));
                return attachments.createImageRun(new ManagedRun(Run.queued(UUID.randomUUID(), sessionId, Instant.now()),
                        prompt, selected, null), request, references);
            }
            validatePrompt(runtime, session, workspace, prompt);
            return newAttempt(sessionId, prompt, selected, null, request);
        }
    }

    private static void requireImageInput(AgentRuntime runtime, String scenario) {
        var capabilities = runtime.descriptor().capabilities();
        if (!"normal".equals(scenario) || !capabilities.contains(RuntimeCapability.IMAGE_INPUT)
                || capabilities.contains(RuntimeCapability.REMOTE_EXECUTION)
                || capabilities.contains(RuntimeCapability.DURABLE_OPERATIONS))
            throw new IllegalArgumentException("The selected runtime/scenario does not support reviewed image input");
    }

    public List<AttachmentStore.Metadata> runAttachments(UUID id) {
        run(id);
        return store instanceof AttachmentStore attachments ? attachments.runAttachments(id) : List.of();
    }

    /** Creates all graph attempts and their dependency bindings in one storage transaction. */
    public Workflow createWorkflow(UUID projectId, String name, int maxConcurrency,
                                   List<WorkflowNodeInput> input, String idempotencyKey) {
        return createWorkflow(projectId, name, maxConcurrency, input, idempotencyKey, null);
    }

    private Workflow createWorkflow(UUID projectId, String name, int maxConcurrency,
                                    List<WorkflowNodeInput> input, String idempotencyKey, WorkflowPlanSource source) {
        ensureOpen();
        List<WorkflowNodeInput> nodes = List.copyOf(input);
        Workflow.validateInputs(name, maxConcurrency, nodes);
        String fingerprint = source == null ? workflowFingerprint(projectId, name, maxConcurrency, nodes) : source.planSha256();
        var replay = store.findIdempotentWorkflow(projectId, idempotencyKey, fingerprint);
        if (replay.isPresent()) return replay.get();
        // Runtime installation probes can block and do not hold the dispatch/approval gate.
        for (WorkflowNodeInput node : nodes) {
            AgentRuntime runtime = requiredRuntime(session(node.sessionId()).runtimeId());
            if (EngineeringProtocol.RUNTIME_ID.equals(runtime.descriptor().id())) throw new StoreConflictException("Engineering plans cannot be detached into local multi-agent graphs");
            if (runtime.descriptor().capabilities().contains(RuntimeCapability.REMOTE_EXECUTION)) {
                throw new IllegalArgumentException("Local workflow DAGs cannot verify remote worktrees; use an independent remote session");
            }
            requireAvailable(runtime);
        }
        synchronized (dispatchGate) {
            ensureOpen();
            replay = store.findIdempotentWorkflow(projectId, idempotencyKey, fingerprint);
            if (replay.isPresent()) return replay.get();
            if (source != null) requireMatchingPlan(projectId, source, nodes);
            Path root = authorizedRepository(projectId);
            requireWorktreeIdle(projectId);
            Instant now = Instant.now();
            List<WorkflowNode> bound = new ArrayList<>();
            List<ManagedRun> attempts = new ArrayList<>();
            Set<UUID> projects = new HashSet<>();
            List<Path> paths = new ArrayList<>();
            String common = null, base = null;
            Map<UUID, WorkspaceAuthorization> grants = new LinkedHashMap<>();
            grants.put(projectId, workspaceAuthorization(projectId));
            for (WorkflowNodeInput node : nodes) {
                Session session = session(node.sessionId());
                if (store.workflowOwnsSession(session.id())) throw new WorktreeConflictException("Choose a fresh session that is not already owned by workflow history");
                ManagedWorktree worktree = store.findManagedWorktreeForProject(session.projectId())
                        .orElseThrow(() -> new WorktreeConflictException("Each workflow node requires an existing managed worktree"));
                if (!worktree.parentProjectId().equals(projectId) || worktree.state() != ManagedWorktree.State.READY
                        || !projects.add(session.projectId())) {
                    throw new WorktreeConflictException("Nodes must use distinct READY managed worktrees of the selected parent project");
                }
                requireWorktreeIdle(session.projectId());
                Path path = canonicalWorkspace(project(session.projectId()));
                WorkspaceAuthorization grant = workspaceAuthorization(session.projectId());
                if (!grant.authorized() || !grant.workspace().equals(path.toString()) || !worktree.workspace().equals(path.toString())) {
                    throw new WorkspaceAuthorizationException("Each node needs independent authorization for its exact canonical managed worktree");
                }
                grants.put(session.projectId(), grant);
                if (paths.stream().anyMatch(old -> path.startsWith(old) || old.startsWith(path))) {
                    throw new WorktreeConflictException("Workflow workspaces must be distinct and must not overlap");
                }
                paths.add(path);
                ManagedGitWorktrees.verifyOwned(root, worktree);
                String observedCommon = WorkflowGitEvidence.requireCleanBase(path, worktree.baseCommit());
                if (!observedCommon.equals(worktree.commonDirectory())) {
                    throw new WorktreeConflictException("The recorded worktree repository identity changed");
                }
                if (common == null) { common = observedCommon; base = worktree.baseCommit(); }
                if (!common.equals(observedCommon) || !base.equals(worktree.baseCommit())) {
                    throw new WorktreeConflictException("All workflow nodes require the same repository and exact base commit");
                }
                AgentRuntime runtime = requiredRuntime(session.runtimeId());
                Path workspace = validateWorkspaceExecution(session, node.scenario(), runtime);
                validatePrompt(runtime, session, workspace, node.prompt());
                Run run = Run.queued(UUID.randomUUID(), session.id(), now);
                attempts.add(new ManagedRun(run, node.prompt(), node.scenario(), null));
                bound.add(new WorkflowNode(node.key(), session.id(), session.projectId(), run.id(), node.dependsOn(),
                        path.toString(), worktree.branch(), worktree.baseCommit(), RunState.QUEUED, session.runtimeId()));
            }
            for (var grant : grants.entrySet()) {
                if (!workspaceAuthorization(grant.getKey()).equals(grant.getValue())) {
                    throw new WorkspaceAuthorizationException("Workspace authorization changed during graph review");
                }
            }
            Workflow workflow = new Workflow(UUID.randomUUID(), projectId, name, maxConcurrency, Workflow.State.RUNNING,
                    bound, now, now, null);
            return store.createWorkflow(workflow, attempts, idempotencyKey, fingerprint, source);
        }
    }

    private record PlannerOutput(String text, String sha256, WorkflowPlanParser.Draft draft) { }
    private record Candidate(Session session, ManagedWorktree worktree, AgentRuntime runtime, Path path) { }

    /** Model text proposes tasks; only the explicitly supplied pool can supply execution identities. */
    public WorkflowPlan previewWorkflowPlan(UUID projectId, UUID sourceRunId, List<UUID> candidateSessionIds,
                                            String name, int maxConcurrency) {
        ensureOpen();
        List<UUID> candidates = List.copyOf(candidateSessionIds);
        if (candidates.isEmpty() || candidates.size() > 256 || new HashSet<>(candidates).size() != candidates.size())
            throw new IllegalArgumentException("Choose 1..256 distinct candidate sessions");
        Map<String, Boolean> available = new LinkedHashMap<>();
        for (UUID id : candidates) {
            AgentRuntime runtime = requiredRuntime(session(id).runtimeId());
            available.computeIfAbsent(runtime.descriptor().id(), ignored -> {
                try { requireLocalWorkflowRuntime(runtime); requireAvailable(runtime); return true; }
                catch (IllegalArgumentException | StoreConflictException | RuntimeUnavailableException unavailable) { return false; }
            });
        }
        synchronized (dispatchGate) {
            ensureOpen();
            PlannerOutput output = plannerOutput(projectId, sourceRunId);
            String title = name == null ? output.draft().name() : name;
            Workflow.requireMetadata(title, maxConcurrency, output.draft().nodes().size());
            Path root = authorizedRepository(projectId);
            requireWorktreeIdle(projectId);
            List<Candidate> eligible = new ArrayList<>();
            for (UUID id : candidates) {
                Session owner = session(id);
                if (!available.getOrDefault(owner.runtimeId(), false)) continue;
                try { eligible.add(reviewWorkflowCandidate(projectId, root, owner)); }
                catch (WorkspaceAuthorizationException | WorktreeConflictException | StoreConflictException unavailable) {
                    // Preview does not reserve or mutate rejected candidates. Admission repeats all checks.
                }
            }
            Map<String, Long> load = new LinkedHashMap<>();
            eligible.forEach(candidate -> load.computeIfAbsent(candidate.session().runtimeId(), store::unfinishedRuntimeCount));
            Map<String, List<Candidate>> repositories = new LinkedHashMap<>();
            for (Candidate candidate : eligible) repositories.computeIfAbsent(candidate.worktree().commonDirectory() + "\0" + candidate.worktree().baseCommit(), ignored -> new ArrayList<>()).add(candidate);
            List<Candidate> matchingBase = repositories.values().stream()
                    .filter(pool -> pool.stream().map(candidate -> candidate.session().projectId()).distinct().count() >= output.draft().nodes().size())
                    .min(java.util.Comparator.comparingLong(pool -> pool.stream().mapToLong(candidate -> load.get(candidate.session().runtimeId())).min().orElse(Long.MAX_VALUE)))
                    .orElseThrow(() -> new StoreConflictException("The candidate pool has too few idle, authorized, admitted worktrees at one common base for every generated task"));
            Set<UUID> selectedProjects = new HashSet<>();
            List<WorkflowNodeInput> nodes = new ArrayList<>();
            List<WorkflowPlan.Assignment> assignments = new ArrayList<>();
            String common = null, base = null;
            for (WorkflowPlanParser.Task task : output.draft().nodes()) {
                final String requiredCommon = common, requiredBase = base;
                Candidate chosen = matchingBase.stream().filter(candidate -> !selectedProjects.contains(candidate.session().projectId()))
                        .filter(candidate -> requiredCommon == null || (candidate.worktree().commonDirectory().equals(requiredCommon)
                                && candidate.worktree().baseCommit().equals(requiredBase)))
                        .min(java.util.Comparator.comparingLong(candidate -> load.get(candidate.session().runtimeId())))
                        .orElseThrow(() -> new StoreConflictException("The candidate pool has too few idle, authorized, admitted worktrees at one common base for every generated task"));
                validatePrompt(chosen.runtime(), chosen.session(), chosen.path(), task.prompt());
                selectedProjects.add(chosen.session().projectId());
                common = chosen.worktree().commonDirectory(); base = chosen.worktree().baseCommit();
                long before = load.get(chosen.session().runtimeId());
                nodes.add(new WorkflowNodeInput(task.key(), chosen.session().id(), task.prompt(), "normal", task.dependsOn()));
                assignments.add(new WorkflowPlan.Assignment(task.key(), chosen.session().id(), chosen.session().runtimeId(),
                        "Authorized idle worktree and admitted runtime; " + before + " unfinished or newly allocated task(s) on this runtime before assignment"));
                load.put(chosen.session().runtimeId(), before + 1);
            }
            return new WorkflowPlan(projectId, sourceRunId, output.sha256(), title, maxConcurrency, null, nodes, assignments);
        }
    }

    public Workflow submitWorkflowPlan(WorkflowPlan plan, String idempotencyKey) {
        Objects.requireNonNull(plan, "plan");
        return createWorkflow(plan.projectId(), plan.name(), plan.maxConcurrency(), plan.nodes(), idempotencyKey,
                new WorkflowPlanSource(plan.sourceRunId(), plan.sourceSha256(), plan.sha256(), Instant.now()));
    }

    private void requireMatchingPlan(UUID projectId, WorkflowPlanSource source, List<WorkflowNodeInput> nodes) {
        PlannerOutput output = plannerOutput(projectId, source.sourceRunId());
        if (!output.sha256().equals(source.sourceSha256()) || output.draft().nodes().size() != nodes.size())
            throw new StoreConflictException("The reviewed planner source changed");
        for (int index = 0; index < nodes.size(); index++) {
            WorkflowPlanParser.Task task = output.draft().nodes().get(index);
            WorkflowNodeInput node = nodes.get(index);
            if (!task.key().equals(node.key()) || !task.prompt().equals(node.prompt())
                    || !task.dependsOn().equals(node.dependsOn()) || !"normal".equals(node.scenario()))
                throw new StoreConflictException("Submitted tasks do not match the exact reviewed model decomposition");
        }
    }

    private PlannerOutput plannerOutput(UUID projectId, UUID sourceRunId) {
        ManagedRun source = requiredRun(sourceRunId);
        Session owner = session(source.run().sessionId());
        if (!owner.projectId().equals(projectId)) throw new StoreConflictException("The planner run must belong to the selected parent project");
        requireConversationSource(source, owner);
        StringBuilder response = new StringBuilder();
        long after = 0;
        do {
            EventPage page = store.readEvents(sourceRunId, after, 1000);
            for (RuntimeEvent event : page.events()) {
                if (event.payload() instanceof EventPayload.TextDelta delta) {
                    if (response.length() + delta.text().length() > WorkflowPlanParser.MAX_OUTPUT_CHARS)
                        throw new IllegalArgumentException("Planner output exceeds the bounded collaboration contract");
                    response.append(delta.text());
                }
                after = event.sequence();
            }
            if (page.events().isEmpty() || after >= page.lastSequence()) break;
        } while (true);
        String text = response.toString();
        return new PlannerOutput(text, sha256(text), WorkflowPlanParser.parse(text));
    }

    private Candidate reviewWorkflowCandidate(UUID parentProjectId, Path root, Session owner) {
        if (store.workflowOwnsSession(owner.id())) throw new StoreConflictException("The candidate session is already owned by a workflow");
        AgentRuntime runtime = requiredRuntime(owner.runtimeId());
        requireLocalWorkflowRuntime(runtime);
        if (runtime instanceof ProfileRuntime profile && !profile.enabled()) throw new StoreConflictException("The candidate runtime is disabled");
        ManagedWorktree worktree = store.findManagedWorktreeForProject(owner.projectId())
                .orElseThrow(() -> new WorktreeConflictException("A candidate needs a managed worktree"));
        if (!worktree.parentProjectId().equals(parentProjectId) || worktree.state() != ManagedWorktree.State.READY)
            throw new WorktreeConflictException("A candidate needs a ready child of the selected project");
        requireWorktreeIdle(owner.projectId());
        Path path = canonicalWorkspace(project(owner.projectId()));
        WorkspaceAuthorization grant = workspaceAuthorization(owner.projectId());
        if (!grant.authorized() || !grant.workspace().equals(path.toString()) || !worktree.workspace().equals(path.toString()))
            throw new WorkspaceAuthorizationException("Authorize this exact managed worktree before assignment");
        ManagedGitWorktrees.verifyOwned(root, worktree);
        if (!WorkflowGitEvidence.requireCleanBase(path, worktree.baseCommit()).equals(worktree.commonDirectory()))
            throw new WorktreeConflictException("Candidate repository identity changed");
        validateWorkspaceExecution(owner, "normal", runtime);
        store.validateWorkflowCandidate(owner.id());
        return new Candidate(owner, worktree, runtime, path);
    }

    private static void requireLocalWorkflowRuntime(AgentRuntime runtime) {
        if (EngineeringProtocol.RUNTIME_ID.equals(runtime.descriptor().id())
                || runtime.descriptor().capabilities().contains(RuntimeCapability.REMOTE_EXECUTION))
            throw new StoreConflictException("Collaboration assignments require a local non-engineering runtime");
    }

    public List<WorkflowAttempt> workflowAttempts(UUID id, int limit, long offset) {
        workflow(id);
        return store.workflowAttempts(id, limit, offset);
    }

    /** Explicit new work on a fresh checkout; never resumes uncertain effects or mutates the prior attempt. */
    public Workflow replaceWorkflowNode(UUID id, String nodeKey, UUID expectedRunId, UUID targetSessionId,
                                        String reason, String idempotencyKey) {
        ensureOpen();
        WorkflowNodeInput.requireKey(nodeKey);
        Objects.requireNonNull(expectedRunId, "expectedRunId"); Objects.requireNonNull(targetSessionId, "targetSessionId");
        if (reason == null || reason.isBlank() || reason.length() > 2048 || reason.indexOf('\0') >= 0)
            throw new IllegalArgumentException("Review the old attempt and provide a replacement reason of 1..2048 characters");
        String fingerprint = IdempotencyRequest.of("start", id, "workflow-replacement", nodeKey,
                expectedRunId.toString(), targetSessionId.toString(), reason).fingerprint();
        var replay = store.findIdempotentWorkflowReplacement(id, idempotencyKey, fingerprint);
        if (replay.isPresent()) return replay.get();
        AgentRuntime runtime = requiredRuntime(session(targetSessionId).runtimeId());
        requireLocalWorkflowRuntime(runtime); requireAvailable(runtime);
        synchronized (dispatchGate) {
            ensureOpen();
            replay = store.findIdempotentWorkflowReplacement(id, idempotencyKey, fingerprint);
            if (replay.isPresent()) return replay.get();
            Workflow workflow = workflow(id);
            WorkflowNode previous = workflow.nodes().stream().filter(node -> node.key().equals(nodeKey)).findFirst()
                    .orElseThrow(() -> new StoreNotFoundException("Workflow node not found"));
            if (!previous.runId().equals(expectedRunId)) throw new StoreConflictException("The reviewed node attempt changed");
            ManagedRun source = requiredRun(expectedRunId);
            Path sourcePath = Path.of(previous.workspace());
            if (!Set.of(RunState.QUEUED, RunState.FAILED, RunState.CANCELED).contains(source.run().state())
                    || active.containsKey(expectedRunId) || store.pendingOperation(expectedRunId).isPresent()
                    || store.findWorkspaceGuard(previous.projectId()).isPresent()
                    || activeWorkspacePaths.values().stream().anyMatch(path -> path.startsWith(sourcePath) || sourcePath.startsWith(path)))
                throw new StoreConflictException("Replacement requires an untouched queued or fully stopped failed/canceled attempt without retained guards or uncertain operations");
            Path root = authorizedRepository(workflow.projectId());
            requireWorktreeIdle(workflow.projectId());
            WorkspaceAuthorization parentGrant = workspaceAuthorization(workflow.projectId());
            Candidate target = reviewWorkflowCandidate(workflow.projectId(), root, session(targetSessionId));
            WorkspaceAuthorization targetGrant = workspaceAuthorization(target.session().projectId());
            ManagedWorktree sourceTree = store.findManagedWorktreeForProject(previous.projectId()).orElseThrow();
            if (target.session().projectId().equals(previous.projectId()) || !target.worktree().commonDirectory().equals(sourceTree.commonDirectory())
                    || !target.worktree().baseCommit().equals(previous.baseCommit()))
                throw new WorktreeConflictException("Use a distinct clean worktree at this workflow's exact repository and base");
            Path executionWorkspace = validateWorkspaceExecution(target.session(), source.scenario(), target.runtime());
            validatePrompt(target.runtime(), target.session(), executionWorkspace, source.prompt());
            if (!parentGrant.equals(workspaceAuthorization(workflow.projectId())) || !targetGrant.equals(workspaceAuthorization(target.session().projectId())))
                throw new WorkspaceAuthorizationException("Workspace authorization changed during replacement review");
            Instant now = Instant.now();
            ManagedRun attempt = new ManagedRun(Run.queued(UUID.randomUUID(), target.session().id(), now), source.prompt(), source.scenario(), null);
            WorkflowNode replacement = new WorkflowNode(nodeKey, target.session().id(), target.session().projectId(), attempt.run().id(),
                    previous.dependsOn(), target.path().toString(), target.worktree().branch(), target.worktree().baseCommit(), RunState.QUEUED, target.session().runtimeId());
            return store.replaceWorkflowNode(id, nodeKey, expectedRunId, replacement, attempt, reason, idempotencyKey, fingerprint);
        }
    }

    public List<Workflow> workflows(UUID projectId, int limit, long offset) {
        ensureOpen();
        if (projectId != null) project(projectId);
        return store.listWorkflows(projectId, limit, offset);
    }

    public Workflow workflow(UUID id) {
        ensureOpen();
        return store.findWorkflow(id).orElseThrow(() -> new StoreNotFoundException("Workflow not found"));
    }

    /** A durable graph freeze precedes cancellation of any owned node process. */
    public Workflow cancelWorkflow(UUID id) {
        ensureOpen();
        synchronized (dispatchGate) {
            Workflow frozen = store.requestWorkflowCancellation(id, Instant.now());
            for (WorkflowNode node : frozen.nodes()) {
                ManagedRun attempt = requiredRun(node.runId());
                if (attempt.run().state().isTerminal()) continue;
                if (attempt.run().state() == RunState.PAUSED && store.findWorkspaceGuard(node.projectId()).isPresent()) {
                    // Uncertain process effects remain guarded until explicit stopped-process reconciliation.
                    continue;
                }
                cancel(node.runId());
            }
            return workflow(id);
        }
    }

    /** Serializes evidence with new dispatch, starts and grants; external filesystem edits are rechecked by the capture helper. */
    public <T> T withWorkflowEvidence(UUID id, java.util.function.Function<Workflow, T> capture) {
        Objects.requireNonNull(capture, "capture");
        synchronized (dispatchGate) {
            ensureOpen();
            Workflow workflow = workflow(id);
            Map<UUID, WorkspaceAuthorization> grants = reviewWorkflowEvidenceWorkspaces(workflow);
            T result = capture.apply(workflow);
            if (!reviewWorkflowEvidenceWorkspaces(workflow).equals(grants)) {
                throw new WorkspaceAuthorizationException("Workspace authorization changed while evidence was captured");
            }
            return result;
        }
    }

    public record WorkflowIntegrationWorkspaces(Workflow workflow, ManagedWorktree target, Path targetWorkspace) { }

    /** Git previews/applications share admission and grant serialization with runtime dispatch. */
    public <T> T withWorkflowIntegration(UUID id, UUID targetProjectId, UUID reservationId,
            java.util.function.Function<WorkflowIntegrationWorkspaces, T> action) {
        Objects.requireNonNull(action, "action");
        synchronized (dispatchGate) {
            ensureOpen();
            Workflow workflow = workflow(id);
            if (workflow.nodes().stream().anyMatch(node -> node.runState() != RunState.SUCCEEDED))
                throw new StoreConflictException("Integration requires successful current attempts for every workflow node");
            Map<UUID, WorkspaceAuthorization> sourceGrants = reviewWorkflowEvidenceWorkspaces(workflow);
            validateIntegrationReservation(id, targetProjectId, reservationId);
            WorkflowIntegrationWorkspaces workspaces = reviewIntegrationTarget(workflow, targetProjectId, reservationId);
            WorkspaceAuthorization targetGrant = workspaceAuthorization(targetProjectId);
            T result = action.apply(workspaces);
            if (!reviewWorkflowEvidenceWorkspaces(workflow).equals(sourceGrants)
                    || !targetGrant.equals(workspaceAuthorization(targetProjectId))
                    || !reviewIntegrationTarget(workflow, targetProjectId, reservationId).equals(workspaces))
                throw new WorkspaceAuthorizationException("The reviewed integration workspace identity or authorization changed");
            return result;
        }
    }

    /** Reconciliation observes/retire an exact retained intent; it grants no new Git execution. */
    public <T> T withWorkflowIntegrationReconciliation(UUID targetProjectId, UUID integrationId,
            java.util.function.Function<ManagedWorktree, T> action) {
        Objects.requireNonNull(action, "action");
        synchronized (dispatchGate) {
            ensureOpen();
            WorkflowIntegration held = integrationStore().findWorkflowIntegration(integrationId)
                    .orElseThrow(() -> new StoreNotFoundException("Workflow integration not found"));
            if (!held.targetProjectId().equals(targetProjectId) || held.state() != WorkflowIntegration.State.RECOVERY_REQUIRED)
                throw new StoreConflictException("Reconciliation requires this target's retained uncertain integration");
            ManagedWorktree target = store.findManagedWorktreeForProject(targetProjectId)
                    .orElseThrow(() -> new StoreNotFoundException("Integration target worktree not found"));
            Path canonical = canonicalWorkspace(project(targetProjectId));
            WorkspaceAuthorization grant = workspaceAuthorization(targetProjectId);
            if (target.state() != ManagedWorktree.State.READY || !grant.authorized()
                    || !grant.workspace().equals(canonical.toString()) || !target.workspace().equals(canonical.toString())
                    || !held.targetWorkspace().equals(canonical.toString()) || !("refs/heads/" + target.branch()).equals(held.targetBranch())
                    || !target.baseCommit().equals(held.baseCommit()))
                throw new WorkspaceAuthorizationException("Reconciliation requires the exact authorized target worktree identity");
            requireUnprotectedWorkspace(canonical);
            requireWorktreeIdle(targetProjectId, integrationId);
            Path root = canonicalWorkspace(project(target.parentProjectId()));
            ManagedGitWorktrees.verifyOwned(root, target);
            T result = action.apply(target);
            if (!grant.equals(workspaceAuthorization(targetProjectId))
                    || !target.equals(store.findManagedWorktreeForProject(targetProjectId).orElseThrow())
                    || !canonical.equals(canonicalWorkspace(project(targetProjectId))))
                throw new WorkspaceAuthorizationException("The integration target changed during reconciliation");
            ManagedGitWorktrees.verifyOwned(root, target);
            return result;
        }
    }

    private WorkflowIntegrationStore integrationStore() {
        if (!(store instanceof WorkflowIntegrationStore integrations)) throw new StoreConflictException("Workflow integration persistence is unavailable");
        return integrations;
    }

    private void validateIntegrationReservation(UUID workflowId, UUID targetProjectId, UUID reservationId) {
        if (reservationId == null) return;
        WorkflowIntegration held = integrationStore().findWorkflowIntegration(reservationId)
                .orElseThrow(() -> new StoreNotFoundException("Workflow integration not found"));
        if (!held.workflowId().equals(workflowId) || !held.targetProjectId().equals(targetProjectId))
            throw new StoreConflictException("The retained integration belongs to another workflow or target");
    }

    private WorkflowIntegrationWorkspaces reviewIntegrationTarget(Workflow workflow, UUID projectId, UUID reservationId) {
        if (store.workflowOwnsProject(workflow.id(), projectId))
            throw new WorktreeConflictException("Integration needs a distinct target outside every historical node attempt");
        Path root = authorizedRepository(workflow.projectId());
        ManagedWorktree target = store.findManagedWorktreeForProject(projectId)
                .orElseThrow(() -> new WorktreeConflictException("Integration requires an existing managed target worktree"));
        ManagedWorktree source = store.findManagedWorktreeForProject(workflow.nodes().getFirst().projectId()).orElseThrow();
        if (!target.parentProjectId().equals(workflow.projectId()) || target.state() != ManagedWorktree.State.READY
                || !target.commonDirectory().equals(source.commonDirectory()) || !target.baseCommit().equals(source.baseCommit()))
            throw new WorktreeConflictException("Integration target must be READY in this workflow's repository and common base");
        Path canonical = canonicalWorkspace(project(projectId));
        WorkspaceAuthorization grant = workspaceAuthorization(projectId);
        if (!grant.authorized() || !grant.workspace().equals(canonical.toString()) || !target.workspace().equals(canonical.toString()))
            throw new WorkspaceAuthorizationException("Authorize the exact integration target worktree before review");
        requireUnprotectedWorkspace(canonical);
        for (WorkflowNode node : workflow.nodes()) {
            Path sourcePath = Path.of(node.workspace());
            if (canonical.startsWith(sourcePath) || sourcePath.startsWith(canonical))
                throw new WorktreeConflictException("The integration target overlaps a workflow source");
        }
        requireWorktreeIdle(projectId, reservationId);
        ManagedGitWorktrees.verifyOwned(root, target);
        return new WorkflowIntegrationWorkspaces(workflow, target, canonical);
    }

    private Map<UUID, WorkspaceAuthorization> reviewWorkflowEvidenceWorkspaces(Workflow workflow) {
        Path root = authorizedRepository(workflow.projectId());
        requireWorktreeIdle(workflow.projectId());
        Map<UUID, WorkspaceAuthorization> grants = new LinkedHashMap<>();
        grants.put(workflow.projectId(), workspaceAuthorization(workflow.projectId()));
        for (WorkflowNode node : workflow.nodes()) {
            if (!requiredRun(node.runId()).run().state().isTerminal()) {
                throw new StoreConflictException("Every node must end before capturing verification evidence");
            }
            requireWorktreeIdle(node.projectId());
            Path canonical = canonicalWorkspace(project(node.projectId()));
            if (activeWorkspacePaths.values().stream().anyMatch(path -> path.startsWith(canonical) || canonical.startsWith(path))) {
                throw new StoreConflictException("A worker still owns a related workspace");
            }
            WorkspaceAuthorization grant = workspaceAuthorization(node.projectId());
            if (!grant.authorized() || !grant.workspace().equals(canonical.toString()) || !node.workspace().equals(canonical.toString())) {
                throw new WorkspaceAuthorizationException("Evidence requires unchanged authorized workspace identities");
            }
            ManagedWorktree worktree = store.findManagedWorktreeForProject(node.projectId()).orElseThrow();
            if (!worktree.parentProjectId().equals(workflow.projectId()) || worktree.state() != ManagedWorktree.State.READY
                    || !worktree.workspace().equals(node.workspace()) || !worktree.branch().equals(node.branch())
                    || !worktree.baseCommit().equals(node.baseCommit())) {
                throw new WorktreeConflictException("The node's recorded managed worktree identity changed");
            }
            ManagedGitWorktrees.verifyOwned(root, worktree);
            grants.put(node.projectId(), grant);
        }
        return Map.copyOf(grants);
    }

    private static String workflowFingerprint(UUID projectId, String name, int maxConcurrency, List<WorkflowNodeInput> nodes) {
        List<String> parts = new ArrayList<>(List.of("workflow-v1", projectId.toString(), name, Integer.toString(maxConcurrency), Integer.toString(nodes.size())));
        for (WorkflowNodeInput node : nodes) {
            parts.addAll(List.of(node.key(), node.sessionId().toString(), node.prompt(), node.scenario(), Integer.toString(node.dependsOn().size())));
            parts.addAll(node.dependsOn());
        }
        // Reuse the canonical length-prefixed UTF-8 encoder; the action is not persisted in run_idempotency.
        return IdempotencyRequest.of("start", projectId, "workflow-fingerprint", parts.toArray(String[]::new)).fingerprint();
    }

    public ManagedRun run(UUID id) {
        ensureOpen();
        return requiredRun(id);
    }

    /** True until the owning runtime session has returned and its cleanup has completed.
     * Remote bridges must not treat a persisted terminal event alone as stopped resources. */
    public boolean executionActive(UUID id) {
        ensureOpen();
        requiredRun(id);
        return active.containsKey(id);
    }

    public List<ManagedRun> runs(UUID sessionId, int limit, long offset) {
        ensureOpen();
        if (sessionId != null) {
            session(sessionId);
        }
        return store.listRuns(sessionId, limit, offset);
    }

    public ManagedRun cancel(UUID id) {
        ensureOpen();
        synchronized (dispatchGate) {
            ManagedRun current = requiredRun(id);
            AgentRuntime runtime = requiredRuntime(session(current.run().sessionId()).runtimeId());
            if ((requiresWorkspace(runtime) || store.workflowForRun(id).isPresent()) && current.run().state() == RunState.PAUSED
                    && store.findWorkspaceGuard(session(current.run().sessionId()).projectId()).isPresent()) {
                throw new StoreConflictException("Reconcile the interrupted workspace before canceling its paused attempt");
            }
            boolean executing = current.run().state() == RunState.RUNNING
                    || current.run().state() == RunState.WAITING_APPROVAL
                    || current.run().state() == RunState.RECOVERING;
            if (requiresWorkspace(runtime) && executing) {
                store.requestCancellation(id, eventTime(current, Instant.now()));
            } else {
                store.cancelRun(id, eventTime(current, Instant.now()));
            }
            CancellationSource token = active.get(id);
            if (token != null) token.cancel();
            return requiredRun(id);
        }
    }

    public ManagedRun retry(UUID id) {
        return retry(id, null);
    }

    public ManagedRun retry(UUID id, String idempotencyKey) {
        ensureOpen();
        requireIndependentAttempt(id);
        IdempotencyRequest request = IdempotencyRequest.of("retry", id, idempotencyKey);
        var existing = store.findIdempotentRun(request);
        if (existing.isPresent()) return existing.get();
        ManagedRun previous = run(id);
        if (!previous.run().state().isTerminal() && previous.run().state() != RunState.PAUSED) {
            throw new StoreConflictException("Only a terminal or paused attempt can be retried");
        }
        Session session = session(previous.run().sessionId());
        AgentRuntime runtime = requiredRuntime(session.runtimeId());
        requireAvailable(runtime);
        synchronized (dispatchGate) {
            ensureOpen();
            existing = store.findIdempotentRun(request);
            if (existing.isPresent()) return existing.get();
            Path workspace = validateWorkspaceExecution(session, previous.scenario(), runtime);
            if (store instanceof AttachmentStore attachments && !attachments.runAttachments(id).isEmpty()) {
                requireImageInput(runtime, previous.scenario());
                validateImageInput(runtime, session, workspace, previous.prompt(), attachments.runImages(id));
            } else validatePrompt(runtime, session, workspace, previous.prompt());
            return newAttempt(previous.run().sessionId(), previous.prompt(), previous.scenario(), id, request);
        }
    }

    /** Requests a cooperative stop only after the runtime has committed its next safe checkpoint. */
    public ManagedRun pause(UUID id) {
        ensureOpen();
        synchronized (dispatchGate) {
            ManagedRun current = requiredRun(id);
            AgentRuntime runtime = requiredRuntime(session(current.run().sessionId()).runtimeId());
            if (!runtime.descriptor().capabilities().contains(RuntimeCapability.RESUME)) {
                throw new RecoveryConflictException("This runtime does not support checkpoint pause or recovery.");
            }
            return store.requestCheckpointPause(id, eventTime(current, Instant.now()));
        }
    }

    /** Returns recovery metadata only; stored prompts, tool results and checkpoint bodies stay private. */
    public CheckpointStatus checkpoint(UUID id) {
        ensureOpen();
        synchronized (dispatchGate) {
            ManagedRun current = requiredRun(id);
            Session session = session(current.run().sessionId());
            AgentRuntime runtime = requiredRuntime(session.runtimeId());
            RunCheckpoint saved = store.findCheckpoint(id).orElse(null);
            RunOperation pending = store.pendingOperation(id).orElse(null);
            UUID continuation = store.resumedRunId(id).orElse(null);
            String reason = null;
            if (store.workflowForRun(id).isPresent()) {
                reason = "Workflow nodes retain checkpoint evidence but cannot create a detached continuation. Inspect and cancel the graph before submitting a new graph.";
            } else if (!runtime.descriptor().capabilities().contains(RuntimeCapability.RESUME)) {
                reason = "This runtime does not support checkpoint recovery.";
            } else if (continuation != null) {
                reason = "This checkpoint already has a continuation; open that attempt.";
            } else if (current.run().state() != RunState.PAUSED) {
                reason = "Checkpoint recovery requires a paused attempt.";
            } else if (active.containsKey(id)) {
                reason = "The original worker is still stopping; wait for cleanup.";
            } else if (current.cancellationRequestedAt() != null) {
                reason = "A cancellation was requested; this attempt cannot be resumed.";
            } else if (pending != null) {
                reason = "An interrupted operation has an unconfirmed outcome. Inspect its effects; it cannot be replayed from this checkpoint.";
            } else if (saved == null) {
                reason = "No committed checkpoint is available for this attempt.";
            } else if (!saved.runtimeId().equals(session.runtimeId())) {
                reason = "The checkpoint runtime does not match this session.";
            } else if (store.findWorkspaceGuard(session.projectId()).isPresent()) {
                reason = "Reconcile the interrupted workspace after confirming that its owned processes have stopped.";
            } else {
                try { validateExecution(session, current.scenario()); }
                catch (RuntimeUnavailableException unavailable) {
                    reason = "The runtime is unavailable; inspect runtime status before recovery.";
                } catch (WorkspaceAuthorizationException | WorktreeConflictException refused) {
                    reason = "The workspace must have a matching active authorization and be ready for execution.";
                }
            }
            CheckpointInfo info = saved == null ? null : new CheckpointInfo(saved.revision(), saved.checkpoint().format(),
                    saved.sha256(), saved.checkpoint().summary(), saved.createdAt());
            return new CheckpointStatus(id, info, pending, continuation, reason == null,
                    reason == null ? "The committed checkpoint can continue after you review the current workspace. Runtime configuration is checked again before submission." : reason,
                    store.isCheckpointPauseRequested(id));
        }
    }

    /** Explicit continuation creates a new linked attempt and atomically consumes the source checkpoint. */
    public ManagedRun resume(UUID id, boolean confirmWorkspaceReviewed, String idempotencyKey) {
        ensureOpen();
        requireIndependentAttempt(id);
        if (!confirmWorkspaceReviewed) {
            throw new IllegalArgumentException("confirmWorkspaceReviewed must be true after reviewing the current workspace and interrupted work");
        }
        IdempotencyRequest request = IdempotencyRequest.of("resume", id, idempotencyKey, "true");
        synchronized (dispatchGate) {
            var existing = store.findIdempotentRun(request);
            if (existing.isPresent()) return existing.get();
            CheckpointStatus status = checkpoint(id);
            if (!status.recoverable()) throw new RecoveryConflictException(status.reason());
            ManagedRun previous = requiredRun(id);
            Session session = session(previous.run().sessionId());
            AgentRuntime runtime = requiredRuntime(session.runtimeId());
            RunCheckpoint saved = store.findCheckpoint(id).orElseThrow();
            Project project = project(session.projectId());
            // Native preflight validates version, policy, workspace identity and budget state without a model request.
            try {
                List<RunImage> images = store instanceof AttachmentStore attachments ? attachments.runImages(id) : List.of();
                if (!images.isEmpty()) requireImageInput(runtime, previous.scenario());
                try (RuntimeSession ignored = runtime.resumeSessionWithImages(new SessionRequest(project), saved.checkpoint().content(), images)) {
                    // The executing worker revalidates the immutable seed again at dispatch.
                }
            } catch (RuntimeException rejected) {
                throw new RecoveryConflictException("The saved checkpoint is invalid or no longer matches this workspace and runtime configuration. No continuation was created.");
            }
            Run child = Run.queued(UUID.randomUUID(), session.id(), Instant.now());
            return store.createResumedRun(new ManagedRun(child, previous.prompt(), previous.scenario(), id),
                    id, saved.revision(), saved.sha256(), request);
        }
    }

    public record CheckpointInfo(long revision, String format, String sha256, String summary, Instant createdAt) {}
    public record CheckpointStatus(UUID runId, CheckpointInfo checkpoint, RunOperation pendingOperation,
                                   UUID resumedRunId, boolean recoverable, String reason, boolean pauseRequested) {}

    public List<Approval> approvals(UUID runId) {
        run(runId);
        return store.listApprovals(runId);
    }

    public Approval decide(UUID approvalId, boolean approved) {
        ensureOpen();
        return store.decideApproval(approvalId, approved, Instant.now());
    }

    public EventPage events(UUID runId, long after, int limit) {
        ensureOpen();
        return store.readEvents(runId, after, limit);
    }

    private ManagedRun newAttempt(UUID sessionId, String prompt, String scenario, UUID previousRunId,
                                  IdempotencyRequest request) {
        if (previousRunId == null) validateInput(prompt, scenario);
        else if (prompt == null || prompt.isBlank() || prompt.length() > MAX_FOLLOW_UP_CONTEXT_CHARS + MAX_PROMPT_CHARS + 2048
                || !SCENARIOS.contains(scenario)) throw new IllegalArgumentException("Invalid persisted attempt input");
        Run run = Run.queued(UUID.randomUUID(), sessionId, Instant.now());
        return store.createRun(new ManagedRun(run, prompt, scenario, previousRunId), request);
    }

    private static void validateInput(String prompt, String scenario) {
        if (prompt == null || prompt.isBlank() || prompt.length() > MAX_PROMPT_CHARS) {
            throw new IllegalArgumentException("prompt must contain 1 to 16384 UTF-16 code units and not be blank");
        }
        if (!SCENARIOS.contains(scenario)) {
            throw new IllegalArgumentException("scenario must be normal, approval or wait");
        }
    }

    private void requireIndependentAttempt(UUID runId) {
        if (isEngineeringRun(runId)) throw new RecoveryConflictException("Engineering attempts cannot be retried or resumed. Inspect uncertain effects, reconcile their target and submit an explicitly reviewed new plan.");
        if (store.workflowForRun(runId).isPresent()) {
            throw new RecoveryConflictException("A workflow node cannot be retried or resumed outside its graph. Inspect and reconcile its workspace, cancel the graph, then submit an explicit new graph.");
        }
    }

    private boolean isEngineeringRun(UUID runId) {
        return EngineeringProtocol.RUNTIME_ID.equals(session(requiredRun(runId).run().sessionId()).runtimeId());
    }

    private Path validateWorkflowNodeWorkspace(ManagedRun run, Session session, Path defaultWorkspace) {
        var workflowId = store.workflowForRun(run.run().id());
        if (workflowId.isEmpty()) return defaultWorkspace;
        Workflow graph = workflow(workflowId.get());
        WorkflowNode node = graph.nodes().stream().filter(item -> item.runId().equals(run.run().id())).findFirst().orElseThrow();
        Path canonical = canonicalWorkspace(project(session.projectId()));
        WorkspaceAuthorization grant = workspaceAuthorization(session.projectId());
        if (!grant.authorized() || !grant.workspace().equals(canonical.toString()) || !node.workspace().equals(canonical.toString())) {
            throw new WorkspaceAuthorizationException("The workflow node workspace authorization or identity changed before dispatch");
        }
        Path root = authorizedRepository(graph.projectId());
        ManagedWorktree worktree = store.findManagedWorktreeForProject(node.projectId()).orElseThrow();
        ManagedGitWorktrees.verifyOwned(root, worktree);
        if (!WorkflowGitEvidence.requireCleanBase(canonical, node.baseCommit()).equals(worktree.commonDirectory())) {
            throw new WorktreeConflictException("Workflow repository identity changed before execution");
        }
        return canonical;
    }

    private void dispatchSafely() {
        if (closing.get() || slots.availablePermits() == 0) {
            return;
        }
        try {
            for (ManagedRun candidate : store.queuedRuns(slots.availablePermits(), dispatchBlockedProjects())) {
                UUID id = candidate.run().id();
                UUID sessionId = candidate.run().sessionId();
                Session metadata = store.findSession(sessionId).orElseThrow();
                AgentRuntime runtime;
                try {
                    runtime = requiredRuntime(metadata.runtimeId());
                    // Local installation/login probes can block; shutdown must remain able
                    // to acquire dispatchGate and interrupt this dispatcher while they run.
                    requireAvailable(runtime);
                } catch (RuntimeException rejected) {
                    if (!closing.get()) failAttempt(id, rejected);
                    continue;
                }
                // Closing and claim/submission cannot cross: once shutdown starts, no queued
                // attempt can be claimed after the shutdown recovery pass.
                synchronized (dispatchGate) {
                    var workflowId = store.workflowForRun(id);
                    if (workflowId.isPresent()) {
                        Workflow graph = workflow(workflowId.get());
                        // A terminal event can precede RuntimeSession.close(). Retain the graph
                        // slot until the actual worker finally releases all of its local ownership.
                        long owned = graph.nodes().stream().filter(node -> active.containsKey(node.runId())).count();
                        if (owned >= graph.maxConcurrency()) continue;
                        WorkflowNode scheduled = graph.nodes().stream().filter(node -> node.runId().equals(id)).findFirst().orElseThrow();
                        if (graph.nodes().stream().anyMatch(node -> scheduled.dependsOn().contains(node.key()) && active.containsKey(node.runId()))) {
                            continue;
                        }
                    }
                    if (closing.get() || !slots.tryAcquire()) {
                        break;
                    }
                    Path workspace = null;
                    try {
                        workspace = validateWorkflowNodeWorkspace(candidate, metadata,
                                validateWorkspaceExecution(metadata, candidate.scenario(), runtime));
                    } catch (RuntimeException rejected) {
                        failAttempt(id, rejected);
                        slots.release();
                        continue;
                    }
                    if (workspace != null) {
                        Path requested = workspace;
                        if (activeWorkspacePaths.values().stream().anyMatch(owned ->
                                requested.startsWith(owned) || owned.startsWith(requested))) {
                            slots.release();
                            continue;
                        }
                        activeWorkspaceProjects.put(metadata.projectId(), id);
                        activeWorkspacePaths.put(id, workspace);
                    }
                    if (activeSessions.putIfAbsent(sessionId, id) != null) {
                        activeWorkspaceProjects.remove(metadata.projectId(), id);
                        activeWorkspacePaths.remove(id);
                        slots.release();
                        continue;
                    }
                    CancellationSource cancellation = new CancellationSource();
                    boolean submitted = false;
                    active.put(id, cancellation);
                    try {
                        store.claimRun(id, workspace == null ? null : workspace.toString(), Instant.now());
                        workers.execute(() -> executeAttempt(candidate, metadata, runtime, cancellation));
                        submitted = true;
                    } catch (StoreConflictException ignored) {
                        // A queued task may be canceled between discovery and the atomic claim.
                    } finally {
                        if (!submitted) {
                            active.remove(id, cancellation);
                            activeSessions.remove(sessionId, id);
                            activeWorkspaceProjects.remove(metadata.projectId(), id);
                            activeWorkspacePaths.remove(id);
                            slots.release();
                        }
                    }
                }
            }
            dispatchFailureReported.set(false);
        } catch (RuntimeException error) {
            if (!closing.get() && dispatchFailureReported.compareAndSet(false, true)) {
                LOG.log(System.Logger.Level.ERROR, "Persisted run dispatch failed; queued work is retained", error);
            }
        }
    }

    /** Exclude in-memory cleanup owners before the SQL page limit, so an old blocked node
     * cannot repeatedly hide ready work belonging to a different graph. Claims still recheck. */
    private Set<UUID> dispatchBlockedProjects() {
        Set<UUID> owners = Set.copyOf(active.keySet());
        Set<UUID> blocked = new HashSet<>(activeWorkspaceProjects.keySet());
        Set<UUID> graphs = new HashSet<>();
        for (UUID runId : owners) store.workflowForRun(runId).ifPresent(graphs::add);
        for (UUID graphId : graphs) {
            Workflow graph = workflow(graphId);
            Set<String> ownedKeys = new HashSet<>();
            for (WorkflowNode node : graph.nodes()) {
                if (owners.contains(node.runId())) ownedKeys.add(node.key());
            }
            for (WorkflowNode node : graph.nodes()) {
                if (ownedKeys.size() >= graph.maxConcurrency() || node.dependsOn().stream().anyMatch(ownedKeys::contains)) {
                    blocked.add(node.projectId());
                }
            }
        }
        return Set.copyOf(blocked);
    }

    private void executeAttempt(ManagedRun attempt, Session metadata, AgentRuntime runtime, CancellationSource cancellation) {
        UUID id = attempt.run().id();
        try {
            if (stopped(cancellation) || requiredRun(id).run().state().isTerminal()) {
                if (!closing.get() && !requiredRun(id).run().state().isTerminal()) {
                    store.cancelRun(id, eventTime(requiredRun(id), Instant.now()));
                }
                return;
            }
            if ("approval".equals(attempt.scenario()) && !approvalGate(id, cancellation)) {
                return;
            }
            if ("wait".equals(attempt.scenario())) {
                appendText(id, "M1 wait fixture is running until canceled. No model or tools are invoked.");
                while (!stopped(cancellation)) {
                    Thread.sleep(50);
                }
                return;
            }
            Project project = store.findProject(metadata.projectId()).orElseThrow();
            validateExecution(metadata, attempt.scenario());
            var seed = store.findResumeCheckpoint(id);
            List<RunImage> images = store instanceof AttachmentStore attachments ? attachments.runImages(id) : List.of();
            if (!images.isEmpty()) requireImageInput(runtime, attempt.scenario());
            try (RuntimeSession runtimeSession = seed.isPresent()
                    ? runtime.resumeSessionWithImages(new SessionRequest(project), seed.get().checkpoint().content(), images)
                    : runtime.openSession(new SessionRequest(project))) {
                java.util.function.Consumer<RuntimeEvent> observer =
                        event -> acceptRuntimeEvent(id, runtime.descriptor().id(), event);
                io.execvori.runtime.spi.ApprovalHandler approvals = new io.execvori.runtime.spi.ApprovalHandler() {
                    @Override public boolean approve(RuntimeApproval request, CancellationToken token) {
                        return providerApproval(id, request, () -> cancellation.isCancellationRequested() || token.isCancellationRequested());
                    }
                    @Override public boolean authorizeRead(RuntimeApproval request, CancellationToken token) {
                        if (!(runtime instanceof ProfileRuntime)) return !cancellation.isCancellationRequested() && !token.isCancellationRequested();
                        return approve(request, token);
                    }
                };
                Run result = !images.isEmpty()
                        ? (runtime.descriptor().capabilities().contains(RuntimeCapability.RESUME)
                            ? runtimeSession.executeWithImages(new RunRequest(id, attempt.prompt()), images, observer, cancellation, approvals, journal(id))
                            : runtimeSession.executeWithImages(new RunRequest(id, attempt.prompt()), images, observer, cancellation, approvals))
                        : (runtime.descriptor().capabilities().contains(RuntimeCapability.RESUME)
                        || runtime.descriptor().capabilities().contains(RuntimeCapability.DURABLE_OPERATIONS))
                        ? runtimeSession.execute(new RunRequest(id, attempt.prompt()), observer, cancellation,
                                approvals, journal(id))
                        : runtimeSession.execute(new RunRequest(id, attempt.prompt()), observer, cancellation, approvals);
                if (!closing.get() && !requiredRun(id).run().state().isTerminal()) {
                    throw new IllegalStateException("Runtime returned without a committed terminal event: " + result.state());
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            if (!closing.get()) {
                cancelAfterInterruption(id);
            }
        } catch (RuntimePauseException paused) {
            if (!closing.get()) {
                store.pauseRun(id, "Paused after committing a checkpoint and stopping local runtime resources. Review and reconcile the workspace before continuing.",
                        eventTime(requiredRun(id), Instant.now()));
            }
        } catch (RuntimeCleanupException uncertain) {
            LOG.log(System.Logger.Level.ERROR, "Runtime cleanup is unconfirmed for run " + id, uncertain);
            if (!closing.get()) {
                store.pauseRun(id, "Runtime cleanup or durable operation completion could not be confirmed. Review the pending operation and reconcile this workspace before further execution.",
                        eventTime(requiredRun(id), Instant.now()));
            }
        } catch (StoreConflictException race) {
            if (!closing.get()) {
                ManagedRun current = requiredRun(id);
                if (!current.run().state().isTerminal() && current.run().state() != RunState.PAUSED) {
                    failAttempt(id, race);
                }
            }
        } catch (RuntimeException error) {
            if (!closing.get()) {
                failAttempt(id, error);
            }
        } finally {
            active.remove(id, cancellation);
            activeSessions.remove(attempt.run().sessionId(), id);
            activeWorkspaceProjects.remove(metadata.projectId(), id);
            activeWorkspacePaths.remove(id);
            slots.release();
        }
    }

    /** Persistence is synchronous: an operation never starts before its durable intent commits. */
    private RuntimeJournal journal(UUID id) {
        return new RuntimeJournal() {
            private void checkPause() {
                if (closing.get()) throw new RuntimePauseException("The local controller is shutting down.");
                if (store.isCheckpointPauseRequested(id) && store.pendingOperation(id).isEmpty()) {
                    throw new RuntimePauseException("Checkpoint pause requested.");
                }
            }

            private void persist(Runnable operation, boolean before) {
                synchronized (dispatchGate) {
                    try {
                        // Closing already suppresses runtime events. Never commit a checkpoint whose
                        // usage/tool evidence could have been discarded during that shutdown window.
                        if (closing.get()) throw new RuntimeCleanupException("The controller stopped accepting operation evidence.");
                        if (before) checkPause();
                        operation.run();
                        checkPause();
                    } catch (RuntimePauseException pause) {
                        throw pause;
                    } catch (RuntimeException failure) {
                        // A failed acknowledgement is not proof that a database commit or tool effect did not happen.
                        throw new RuntimeCleanupException("The native operation journal could not confirm a durable checkpoint; retain workspace ownership for review.");
                    }
                }
            }

            @Override public void save(RuntimeCheckpoint checkpoint) {
                persist(() -> store.saveCheckpoint(id, checkpoint, eventTime(requiredRun(id), Instant.now())), false);
            }
            @Override public void begin(String operationId, String kind, String description) {
                persist(() -> store.beginOperation(id, operationId, kind, description,
                        eventTime(requiredRun(id), Instant.now())), true);
            }
            @Override public void complete(String operationId, RuntimeCheckpoint checkpoint) {
                persist(() -> store.completeOperation(id, operationId, checkpoint,
                        eventTime(requiredRun(id), Instant.now())), false);
            }
        };
    }

    private boolean approvalGate(UUID id, CancellationSource cancellation) throws InterruptedException {
        Approval requested = store.requestApproval(id, UUID.randomUUID(),
                "Allow the demonstration runtime to continue? This grants no tool or filesystem access.", Instant.now());
        while (!stopped(cancellation)) {
            Approval approval = store.findApproval(requested.id()).orElseThrow();
            if (approval.status() == ApprovalStatus.APPROVED) {
                store.append(id, UUID.randomUUID(), "control", EventType.STATE_CHANGED,
                        new EventPayload.StateChanged(RunState.WAITING_APPROVAL, RunState.RUNNING),
                        RunState.WAITING_APPROVAL, RunState.RUNNING, Instant.now());
                return true;
            }
            if (approval.status() == ApprovalStatus.DENIED) {
                store.append(id, UUID.randomUUID(), "control", EventType.RUN_FINISHED,
                        new EventPayload.RunFinished(RunState.FAILED, "The demonstration approval was denied."),
                        RunState.WAITING_APPROVAL, RunState.FAILED, Instant.now());
                return false;
            }
            if (approval.status() == ApprovalStatus.EXPIRED) {
                return false;
            }
            Thread.sleep(50);
        }
        return false;
    }

    private void acceptRuntimeEvent(UUID id, String runtimeId, RuntimeEvent event) {
        synchronized (dispatchGate) {
            ManagedRun current = requiredRun(id);
            if (closing.get() || current.run().state().isTerminal()) return;
            if (!event.runId().equals(id) || !event.source().equals(runtimeId) || event.schemaVersion() != 1) {
                throw new IllegalArgumentException("Runtime event identity is invalid");
            }
            if (event.payload() instanceof EventPayload.StateChanged change) {
                if (change.previous() == RunState.QUEUED && change.current() == RunState.RUNNING) return;
                throw new IllegalArgumentException("Runtime cannot bypass control-plane state transitions");
            }
            if (event.type() == EventType.APPROVAL_REQUESTED || event.type() == EventType.APPROVAL_RESOLVED
                    || event.type() == EventType.CANCELLATION_REQUESTED || event.type() == EventType.CHECKPOINT_SAVED
                    || event.type() == EventType.OPERATION_STARTED || event.type() == EventType.RUN_RESUMED
                    || event.type() == EventType.CHECKPOINT_PAUSE_REQUESTED) {
                throw new IllegalArgumentException("Runtime must use the approval, cancellation and checkpoint control boundaries");
            }
            RunState next = event.payload() instanceof EventPayload.RunFinished finished
                    ? finished.state() : current.run().state();
            store.append(id, event.eventId(), event.source(), event.type(), event.payload(),
                    current.run().state(), next, eventTime(current, event.timestamp()));
        }
    }

    private boolean providerApproval(UUID id, RuntimeApproval request, CancellationToken cancellation) {
        if (stopped(cancellation)) return false;
        String description = request.operation() + "\n" + request.description();
        AgentRuntime runtime = requiredRuntime(session(requiredRun(id).run().sessionId()).runtimeId());
        ProfileRuntime.Decision decision = runtime instanceof ProfileRuntime profile
                ? profile.decision(request) : ProfileRuntime.Decision.ASK;
        if (runtime instanceof ProfileRuntime profile) description += "\n\nPermission policy: " + profile.binding().policy()
                + "\nImmutable configuration: " + profile.binding().runtimeId() + "\nPolicy decision: " + decision;
        if (description.length() > 65_536) throw new IllegalArgumentException("Provider approval exceeds its display limit");
        UUID approvalId = UUID.nameUUIDFromBytes((id + "\0" + request.providerRequestId()).getBytes(StandardCharsets.UTF_8));
        Approval approval;
        synchronized (dispatchGate) {
            ManagedRun current = requiredRun(id);
            if (stopped(cancellation) || current.cancellationRequestedAt() != null) return false;
            approval = store.requestApproval(id, approvalId, description, eventTime(current, Instant.now()));
            if (approval.status() == ApprovalStatus.PENDING && decision != ProfileRuntime.Decision.ASK)
                approval = store.decideApproval(approvalId, decision == ProfileRuntime.Decision.APPROVE, eventTime(requiredRun(id), Instant.now()));
        }
        try {
            while (!stopped(cancellation)) {
                approval = store.findApproval(approvalId).orElseThrow();
                if (approval.status() == ApprovalStatus.APPROVED || approval.status() == ApprovalStatus.DENIED) {
                    // A declined operation need not terminate the whole provider turn. Return to
                    // running while the provider receives the scoped refusal and decides how to finish.
                    synchronized (dispatchGate) {
                        ManagedRun current = requiredRun(id);
                        if (stopped(cancellation) || current.cancellationRequestedAt() != null) return false;
                        if (current.run().state() == RunState.WAITING_APPROVAL) {
                            store.resumeAfterApproval(id, approvalId, eventTime(current, Instant.now()));
                        }
                        return approval.status() == ApprovalStatus.APPROVED;
                    }
                }
                if (approval.status() == ApprovalStatus.EXPIRED) return false;
                Thread.sleep(50);
            }
            return false;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private AgentRuntime requiredRuntime(String id) {
        AgentRuntime runtime = registry.get(id);
        if (runtime == null) throw new IllegalArgumentException("Unknown runtime: " + id);
        return runtime;
    }

    private static boolean requiresWorkspace(AgentRuntime runtime) {
        return runtime.descriptor().capabilities().contains(RuntimeCapability.WORKSPACE_EXECUTION);
    }

    private static void requireAvailable(AgentRuntime runtime) {
        RuntimeAvailability status = runtime.availability();
        if (!status.available()) throw new RuntimeUnavailableException(status.message());
    }

    private Path validateExecution(Session session, String scenario) {
        AgentRuntime runtime = requiredRuntime(session.runtimeId());
        requireAvailable(runtime);
        return validateWorkspaceExecution(session, scenario, runtime);
    }

    /** Called only after the current grant and protected-path checks; never starts execution. */
    private void validatePrompt(AgentRuntime runtime, Session session, Path workspace, String prompt) {
        Project project = project(session.projectId());
        Project scoped = workspace == null ? project : new Project(project.id(), project.name(), workspace, project.createdAt());
        runtime.validatePrompt(new SessionRequest(scoped), prompt);
    }

    private void validateImageInput(AgentRuntime runtime, Session session, Path workspace, String prompt, List<RunImage> images) {
        Project project = project(session.projectId());
        Project scoped = workspace == null ? project : new Project(project.id(), project.name(), workspace, project.createdAt());
        runtime.validateImages(new SessionRequest(scoped), prompt, images);
    }

    private Path validateWorkspaceExecution(Session session, String scenario, AgentRuntime runtime) {
        requireManagedWorktreeReady(session.projectId());
        if (!requiresWorkspace(runtime)) return null;
        if (!"normal".equals(scenario)) throw new IllegalArgumentException("Fixture scenarios are only available for the stub");
        Project project = store.findProject(session.projectId()).orElseThrow();
        Path canonical = canonicalWorkspace(project);
        requireUnprotectedWorkspace(canonical);
        WorkspaceAuthorization grant = store.findWorkspaceAuthorization(project.id())
                .orElseThrow(() -> new WorkspaceAuthorizationException("Workspace execution has not been authorized"));
        if (!grant.authorized() || !Path.of(grant.workspace()).equals(canonical)) {
            throw new WorkspaceAuthorizationException("Workspace execution requires a matching current authorization");
        }
        store.findWorkspaceGuard(project.id()).ifPresent(guard -> {
            RunState state = requiredRun(guard.runId()).run().state();
            if (state == RunState.PAUSED || state.isTerminal()) {
                throw new WorkspaceAuthorizationException("An interrupted workspace execution must be reconciled before another attempt");
            }
        });
        return canonical;
    }

    private static Path canonicalWorkspace(Project project) {
        try {
            Path canonical = project.workspace().toRealPath();
            if (!Files.isDirectory(canonical) || canonical.getParent() == null) {
                throw new WorkspaceAuthorizationException("Workspace must be an existing non-root directory");
            }
            return canonical;
        } catch (IOException error) {
            throw new WorkspaceAuthorizationException("Workspace must be an existing accessible directory");
        }
    }

    private void requireUnprotectedWorkspace(Path canonical) {
        if (protectedHostPaths.stream().anyMatch(protectedPath -> canonical.startsWith(protectedPath) || protectedPath.startsWith(canonical)))
            throw new WorkspaceAuthorizationException("The workspace overlaps the private application configuration directory");
    }

    private static Instant eventTime(ManagedRun current, Instant proposed) {
        return proposed.isBefore(current.run().updatedAt()) ? current.run().updatedAt() : proposed;
    }

    private void appendText(UUID id, String text) {
        store.append(id, UUID.randomUUID(), "stub", EventType.TEXT_DELTA, new EventPayload.TextDelta(text),
                RunState.RUNNING, RunState.RUNNING, Instant.now());
    }

    private void cancelAfterInterruption(UUID id) {
        try {
            if (!requiredRun(id).run().state().isTerminal()) {
                if (store.pendingOperation(id).isPresent()) store.pauseRun(id,
                        "An operation outcome remains unconfirmed after interruption. Inspect its effects before reconciliation; the operation will not be replayed.",
                        eventTime(requiredRun(id), Instant.now()));
                else store.cancelRun(id, Instant.now());
            }
        } catch (RuntimeException error) {
            LOG.log(System.Logger.Level.ERROR, "Unable to record interrupted fixture cancellation", error);
        }
    }

    private void failAttempt(UUID id, RuntimeException error) {
        LOG.log(System.Logger.Level.ERROR, "Execution failed for run " + id, error);
        try {
            ManagedRun current = requiredRun(id);
            if (!current.run().state().isTerminal() && current.run().state() != RunState.PAUSED) {
                if (store.pendingOperation(id).isPresent()) {
                    store.pauseRun(id, "Execution stopped with an unconfirmed operation outcome. Retain its workspace guard and inspect the target before reconciliation.",
                            eventTime(current, Instant.now()));
                    return;
                }
                store.append(id, UUID.randomUUID(), "control", EventType.RUN_FINISHED,
                        new EventPayload.RunFinished(RunState.FAILED, "Execution failed. See local diagnostics."),
                        current.run().state(), RunState.FAILED, eventTime(current, Instant.now()));
            }
        } catch (RuntimeException persistenceError) {
            LOG.log(System.Logger.Level.ERROR, "Unable to persist run failure; recovery will reconcile it", persistenceError);
        }
    }

    private ManagedRun requiredRun(UUID id) {
        return store.findRun(id).orElseThrow(() -> new StoreNotFoundException("Run not found"));
    }

    private boolean stopped(CancellationToken cancellation) {
        return closing.get() || cancellation.isCancellationRequested() || Thread.currentThread().isInterrupted();
    }

    private void ensureOpen() {
        if (closing.get()) {
            throw new StoreConflictException("The local controller is shutting down");
        }
    }

    private static ThreadFactory namedThreads(String prefix) {
        AtomicInteger count = new AtomicInteger();
        return work -> {
            Thread thread = new Thread(work, prefix + "-" + count.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    /** Stops owned threads before the independently owned store is closed. */
    @Override
    public synchronized void close() {
        synchronized (dispatchGate) {
            if (!closing.compareAndSet(false, true)) {
                return;
            }
            dispatcher.shutdownNow();
            active.values().forEach(CancellationSource::cancel);
            workers.shutdownNow();
        }
        for (AgentRuntime runtime : registry.values()) {
            try { runtime.close(); }
            catch (RuntimeException error) { LOG.log(System.Logger.Level.ERROR, "Runtime shutdown failed", error); }
        }
        // Preserve caller cancellation, but do not let an already-interrupted caller skip
        // joining owned threads and close their independently owned database underneath them.
        boolean interrupted = Thread.interrupted();
        try {
            for (ExecutorService executor : List.of(dispatcher, workers)) {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (!executor.isTerminated()) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) {
                        LOG.log(System.Logger.Level.WARNING,
                                "Controller executor did not stop within the shutdown deadline: "
                                        + (executor == dispatcher ? "dispatcher" : "workers"));
                        break;
                    }
                    try {
                        executor.awaitTermination(remaining, TimeUnit.NANOSECONDS);
                    } catch (InterruptedException error) {
                        interrupted = true;
                    }
                }
            }
            store.recoverInterrupted(Instant.now());
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
