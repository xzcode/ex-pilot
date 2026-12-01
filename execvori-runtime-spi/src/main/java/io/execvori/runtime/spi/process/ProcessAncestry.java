package io.execvori.runtime.spi.process;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Tracks only children whose live parent and creation times establish ownership.
 * A PID, or the descendant list of an exited process, does not establish ownership:
 * Windows can retain a child's old parent PID after that PID has been reused.
 * The caller remains responsible for stopping the original {@link Process}.
 */
public final class ProcessAncestry {
    private static final int MAX_OBSERVED = 4096;
    private final Process rootProcess;
    private final ProcessHandle root;
    private Identity rootIdentity;
    private final Map<Identity, ProcessHandle> descendants = new LinkedHashMap<>();
    private final Map<Identity, ProcessHandle> unconfirmed = new LinkedHashMap<>();
    private boolean unknownOwnership;

    public ProcessAncestry(Process rootProcess) {
        this.rootProcess = Objects.requireNonNull(rootProcess);
        this.root = rootProcess.toHandle();
        // Fast commands may already have exited. Never enumerate their old PID.
        if (rootProcess.isAlive()) rootIdentity = identify(root);
    }

    /** Observes direct children of still-live, previously identified owned processes. */
    public synchronized void observe() {
        descendants.entrySet().removeIf(entry ->
                state(new Owned(entry.getKey(), entry.getValue())) == State.EXITED);
        List<Owned> parents = new ArrayList<>();
        if (rootProcess.isAlive()) {
            if (rootIdentity == null) rootIdentity = identify(root);
            if (rootIdentity != null) parents.add(new Owned(rootIdentity, root));
            // Process.isAlive can lag behind the OS until the Java reaper callback runs.
            // A vanished root handle is an exit, not an unidentified live process.
            else if (rootProcess.isAlive() && root.isAlive()) unknownOwnership = true;
        }
        descendants.forEach((identity, handle) -> parents.add(new Owned(identity, handle)));
        for (int index = 0; index < parents.size(); index++) {
            Owned parent = parents.get(index);
            for (Owned child : children(parent)) {
                if (!descendants.containsKey(child.identity())) {
                    if (descendants.size() >= MAX_OBSERVED) { unknownOwnership = true; return; }
                    descendants.put(child.identity(), child.handle());
                    parents.add(child);
                }
                unconfirmed.remove(child.identity());
            }
        }
    }

    /** Stops verified descendants only. It never stops the root or an uncertain candidate. */
    public synchronized void destroyDescendants(boolean forcibly) {
        List<Owned> owned = descendants.entrySet().stream()
                .map(entry -> new Owned(entry.getKey(), entry.getValue())).toList();
        for (int index = owned.size() - 1; index >= 0; index--) {
            Owned child = owned.get(index);
            if (state(child) != State.ALIVE) continue;
            try {
                if (forcibly) child.handle().destroyForcibly();
                else child.handle().destroy();
            } catch (RuntimeException unavailable) { unknownOwnership = true; }
        }
    }

    /** True only after all previously verified process instances have exited. */
    public synchronized boolean descendantsStopped() {
        return descendants.entrySet().stream().noneMatch(entry ->
                state(new Owned(entry.getKey(), entry.getValue())) != State.EXITED);
    }

    /** An uncertain live candidate prevents a caller from claiming complete cleanup. */
    public synchronized boolean hasUnconfirmedDescendants() {
        unconfirmed.entrySet().removeIf(entry ->
                state(new Owned(entry.getKey(), entry.getValue())) == State.EXITED);
        return unknownOwnership || !unconfirmed.isEmpty();
    }

    private List<Owned> children(Owned parent) {
        State before = state(parent);
        if (before != State.ALIVE) {
            if (before == State.UNKNOWN) unknownOwnership = true;
            return List.of();
        }
        List<ProcessHandle> candidates;
        try (var children = parent.handle().children()) {
            candidates = children.limit(MAX_OBSERVED + 1L).toList();
        } catch (RuntimeException unavailable) {
            unknownOwnership = true;
            return List.of();
        }
        if (candidates.size() > MAX_OBSERVED) {
            unknownOwnership = true;
            return List.of();
        }
        List<Owned> proven = new ArrayList<>();
        for (ProcessHandle candidate : candidates) {
            Identity identity = identify(candidate);
            if (identity == null) {
                try { if (candidate.isAlive()) unknownOwnership = true; }
                catch (RuntimeException unavailable) { unknownOwnership = true; }
                continue;
            }
            // An older process cannot be this parent's child, even if its stale PPID matches.
            if (identity.startedAt().isBefore(parent.identity().startedAt())) continue;
            Owned child = new Owned(identity, candidate);
            if (identity.equals(parent.identity()) || identity.equals(rootIdentity)) continue;
            boolean related = false;
            try {
                var reportedParent = candidate.parent();
                related = reportedParent.isPresent()
                        && state(new Owned(parent.identity(), reportedParent.get())) == State.ALIVE;
            } catch (RuntimeException unavailable) {
                // Preserve the candidate as uncertain; never turn missing identity into authority.
            }
            if (related && state(child) == State.ALIVE) proven.add(child);
            else rememberUnconfirmed(child);
        }
        // The parent can exit while the OS enumerates children. A previous isAlive check
        // does not authorize candidates from the resulting stale parent-PID snapshot.
        if (state(parent) != State.ALIVE) {
            proven.forEach(this::rememberUnconfirmed);
            return List.of();
        }
        return proven;
    }

    private void rememberUnconfirmed(Owned candidate) {
        if (state(candidate) == State.EXITED) return;
        if (unconfirmed.size() >= MAX_OBSERVED) { unknownOwnership = true; return; }
        unconfirmed.putIfAbsent(candidate.identity(), candidate.handle());
    }

    private static Identity identify(ProcessHandle handle) {
        try {
            if (!handle.isAlive()) return null;
            var startedAt = handle.info().startInstant();
            return startedAt.isPresent() && handle.isAlive()
                    ? new Identity(handle.pid(), startedAt.get()) : null;
        } catch (RuntimeException unavailable) { return null; }
    }

    private static State state(Owned owned) {
        try {
            ProcessHandle handle = owned.handle();
            if (handle.pid() != owned.identity().pid() || !handle.isAlive()) return State.EXITED;
            var startedAt = handle.info().startInstant();
            if (startedAt.isEmpty()) return handle.isAlive() ? State.UNKNOWN : State.EXITED;
            if (!startedAt.get().equals(owned.identity().startedAt())) return State.EXITED;
            return handle.isAlive() ? State.ALIVE : State.EXITED;
        } catch (RuntimeException unavailable) { return State.UNKNOWN; }
    }

    private enum State { ALIVE, EXITED, UNKNOWN }
    private record Identity(long pid, Instant startedAt) { }
    private record Owned(Identity identity, ProcessHandle handle) { }
}
