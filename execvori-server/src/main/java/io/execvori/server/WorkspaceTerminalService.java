package io.execvori.server;

import io.execvori.control.ExecutionService;
import io.execvori.control.WorkspaceAuthorizationException;
import io.execvori.control.store.ExecutionStore;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.control.store.TerminalLease;
import io.execvori.control.store.TerminalStore;
import io.execvori.runtime.spi.process.ProcessAncestry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Opt-in local operator terminal. A shell has the OS account's authority, not an Agent sandbox.
 * No automatic process restart; every potentially started shell retains a recovery receipt
 * until explicit reconciliation, since detached descendants cannot be proved absent.
 */
@Service
final class WorkspaceTerminalService implements AutoCloseable {
    private static final int MAX_TRACKED = 4;
    private final ExecutionService executions;
    private final TerminalStore store;
    private final ExecutionStore storage;
    private final boolean enabled;
    private final Map<UUID, Live> live = new ConcurrentHashMap<>();
    private boolean closed;

    WorkspaceTerminalService(ExecutionService executions, ExecutionStore store,
            @Value("${execvori.terminal.enabled:false}") boolean enabled) {
        this.executions = executions;
        this.store = (TerminalStore) store;
        this.storage = store;
        this.enabled = enabled;
    }

    record Availability(boolean available, String reason) { }
    record Status(TerminalLease lease, boolean tracked, boolean connected, boolean stopping, boolean cleanupConfirmed,
                  String shell) { }
    record Accepted(boolean queued) { }

    Availability availability() {
        if (!enabled) return new Availability(false, "Local interactive terminals are disabled by the operator");
        try { shellCommand(); }
        catch (RuntimeException unsupported) {
            return new Availability(false, "This host does not provide a supported fixed local shell executable");
        }
        return new Availability(true, "Local unrestricted operator shell; explicit reconciliation is required after stop");
    }

    List<TerminalLease> list(UUID project, int limit, long offset) { return store.listTerminals(project, limit, offset); }

    Status status(UUID project, UUID id) {
        TerminalLease lease = lease(project, id);
        Live session = live.get(id);
        return new Status(lease, session != null, session != null && lease.state() == TerminalLease.State.ACTIVE && !session.stopping.get(),
                session != null && session.stopping.get() && !session.done,
                session != null && session.done && session.cleanupConfirmed, windows() ? "cmd.exe" : "/bin/sh");
    }

    synchronized Status start(UUID project, UUID id, String confirmedWorkspace, boolean confirmedShell, WorkspacePty.Size size) {
        if (closed || !availability().available()) throw new StoreConflictException("Local interactive terminal is unavailable");
        if (!confirmedShell) throw new IllegalArgumentException("Explicit unrestricted local shell confirmation is required");
        // Idempotent lookup never relaunches a retained/released intent.
        var previous = store.findTerminal(id);
        if (previous.isPresent()) return status(project, id);
        if (live.size() >= MAX_TRACKED) throw new StoreConflictException("Close and reconcile an existing terminal before opening another");
        String canonical = executions.inspectWorkspace(project, Path::toString);
        if (!canonical.equals(confirmedWorkspace)) throw new IllegalArgumentException("Confirm the exact authorized workspace");
        TerminalLease reserved = executions.reserveTerminal(project, id);
        WorkspacePty pty = null;
        boolean launchAttempted = false;
        try {
            Object identity = executions.terminalAuthority(project, id, TerminalLease.State.RESERVED, this::identity);
            Path root = Path.of(reserved.workspace());
            launchAttempted = true;
            pty = WorkspacePty.start(root, shellCommand(), environment(), size);
            // Register the exact Process object before any fallible OS identity query.
            Live session = new Live(reserved, pty, identity);
            live.put(id, session);
            ProcessHandle handle = pty.rootHandle();
            Instant born = handle.info().startInstant().orElseThrow(() -> new IOException("Terminal process birth time unavailable"));
            session.ancestry = pty.ancestry(handle);
            session.ancestry.observe();
            // Check the original directory again before recording ACTIVE; a concurrent revocation
            // is also rejected transactionally by activateTerminal.
            executions.terminalAuthority(project, id, TerminalLease.State.RESERVED, path -> {
                if (!identity.equals(identity(path))) throw new WorkspaceAuthorizationException("Terminal workspace identity changed");
                return null;
            });
            store.activateTerminal(id, handle.pid(), born, Instant.now());
            session.begin();
            return status(project, id);
        } catch (IOException | RuntimeException | LinkageError failed) {
            Live session = live.get(id);
            if (launchAttempted) {
                if (session != null) session.stop();
                else if (pty != null) {
                    // Identity could not be established. Stop the exact owned root; never kill by PID.
                    WorkspacePty owned = pty;
                    Thread.ofVirtual().start(() -> { try { owned.close(); } catch (IOException ignored) { } });
                }
                store.requireTerminalRecovery(id, Instant.now());
            } else {
                TerminalLease current = lease(project,id);
                if (current.state() == TerminalLease.State.RESERVED)
                    store.releaseTerminal(id, TerminalLease.State.RESERVED, TerminalLease.Disposition.NOT_STARTED, Instant.now());
            }
            throw new StoreConflictException("Terminal launch was refused or unconfirmed; inspect the retained ownership record");
        }
    }

    WorkspacePty.Snapshot read(UUID project, UUID id, long offset, int limit) {
        TerminalLease current = lease(project,id);
        Live session = live.get(id);
        if (session == null || (current.state()!=TerminalLease.State.ACTIVE && current.state()!=TerminalLease.State.RECOVERY_REQUIRED))
            throw new StoreConflictException("No retained terminal output is available");
        // A stopped shell's final output remains readable only under its original current grant.
        return executions.terminalAuthority(project, id, current.state(), path -> {
            session.checkIdentity(path);
            return session.pty.read(offset, limit);
        });
    }

    Accepted input(UUID project, UUID id, byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > WorkspacePty.MAX_INPUT_BYTES)
            throw new IllegalArgumentException("Terminal input must contain 1–16384 bytes");
        return enqueue(project,id,new Input(bytes.clone()));
    }

    Accepted resize(UUID project, UUID id, WorkspacePty.Size size) {
        return enqueue(project,id,new Resize(size));
    }

    private Accepted enqueue(UUID project, UUID id, Command command) {
        Live session = active(project,id);
        return executions.terminalAuthority(project,id,TerminalLease.State.ACTIVE,path -> {
            session.checkIdentity(path);
            if (session.stopping.get() || !session.commands.offer(command))
                throw new StoreConflictException("Terminal input is unavailable or its bounded queue is full");
            return new Accepted(true);
        });
    }

    synchronized Status stop(UUID project, UUID id) {
        TerminalLease lease = lease(project,id);
        Live session = live.get(id);
        if (session != null) session.stop();
        if (lease.ownsWorkspace()) store.requireTerminalRecovery(id,Instant.now());
        return status(project,id);
    }

    synchronized Status reconcile(UUID project, UUID id, boolean reviewed) {
        if (!reviewed) throw new IllegalArgumentException("Confirm all terminal processes stopped and workspace effects reviewed");
        TerminalLease current = lease(project,id);
        if (current.state() != TerminalLease.State.RECOVERY_REQUIRED)
            throw new StoreConflictException("Only a recovery-required terminal can be reconciled");
        Live session = live.get(id);
        if (session != null && (!session.done || !session.cleanupConfirmed))
            throw new StoreConflictException("Local root, stream or known-descendant cleanup remains unconfirmed");
        if (current.processId() != null) {
            var handle = ProcessHandle.of(current.processId());
            if (handle.isPresent() && handle.get().isAlive()) {
                var start = handle.get().info().startInstant();
                if (start.isEmpty() || start.get().equals(current.processStartedAt()))
                    throw new StoreConflictException("The original terminal process may still be alive");
            }
        }
        store.releaseTerminal(id,TerminalLease.State.RECOVERY_REQUIRED,TerminalLease.Disposition.OPERATOR_RECONCILED,Instant.now());
        live.remove(id);
        return status(project,id);
    }

    private TerminalLease lease(UUID project, UUID id) {
        return store.findTerminal(id).filter(item -> item.projectId().equals(project))
                .orElseThrow(() -> new StoreNotFoundException("Terminal ownership record not found"));
    }

    private Live active(UUID project, UUID id) {
        var current = lease(project,id);
        var session = live.get(id);
        if (current.state() != TerminalLease.State.ACTIVE || session == null || session.stopping.get())
            throw new StoreConflictException("Terminal is not connected; no command was sent");
        return session;
    }

    private Object identity(Path path) {
        try { return java.util.Objects.requireNonNull(storage.workspaceDirectoryIdentity(path)); }
        catch (IOException | RuntimeException failure) {
            throw new WorkspaceAuthorizationException("Terminal directory identity is unavailable");
        }
    }

    private static boolean windows() { return System.getProperty("os.name","").startsWith("Windows"); }
    private static List<String> shellCommand() {
        if (windows()) {
            String root=System.getenv("SystemRoot");
            if(root==null)throw new IllegalStateException("Windows system directory unavailable");
            Path shell=Path.of(root,"System32","cmd.exe").toAbsolutePath().normalize();
            if(!Files.isRegularFile(shell))throw new IllegalStateException("Windows command processor unavailable");
            // /D suppresses registry AutoRun; no user-provided executable or startup command.
            return List.of(shell.toString(),"/D","/Q");
        }
        String os=System.getProperty("os.name","");
        if(!(os.equals("Linux")||os.equals("Mac OS X"))||!Files.isExecutable(Path.of("/bin/sh")))
            throw new IllegalStateException("Unix shell unavailable");
        return List.of("/bin/sh","-i");
    }

    private static Map<String,String> environment() {
        // Never copy all server environment variables into an unrestricted shell. In particular,
        // API keys and provider/Java injection configuration are not forwarded.
        Map<String,String> env = new HashMap<>();
        if (windows()) {
            for (String key : List.of("SystemRoot","WINDIR","COMSPEC","PATH","PATHEXT","TEMP","TMP","USERPROFILE","USERNAME","HOMEDRIVE","HOMEPATH"))
                if(System.getenv(key)!=null)env.put(key,System.getenv(key));
            env.put("PROMPT","EX Pilot $G ");
            env.put("TERM","xterm-256color");
        } else {
            for (String key : List.of("HOME","USER","LOGNAME","LANG","LC_ALL","LC_CTYPE","PATH"))
                if (System.getenv(key)!=null) env.put(key,System.getenv(key));
            env.putIfAbsent("PATH","/usr/bin:/bin");
            env.put("TERM","xterm-256color");
            env.put("PS1","EX Pilot $ ");
        }
        return Map.copyOf(env);
    }

    private sealed interface Command permits Input,Resize { }
    private record Input(byte[] bytes) implements Command { }
    private record Resize(WorkspacePty.Size size) implements Command { }

    private final class Live {
        final TerminalLease lease;
        final WorkspacePty pty;
        volatile ProcessAncestry ancestry;
        final Object identity;
        final AtomicBoolean stopping = new AtomicBoolean();
        final ArrayBlockingQueue<Command> commands = new ArrayBlockingQueue<>(16);
        volatile Thread writer, monitor;
        volatile boolean done, cleanupConfirmed;

        Live(TerminalLease lease, WorkspacePty pty, Object identity) {
            this.lease=lease;this.pty=pty;this.identity=identity;
        }
        void checkIdentity(Path path) {
            if (!identity.equals(WorkspaceTerminalService.this.identity(path)))
                throw new WorkspaceAuthorizationException("Terminal workspace directory identity changed");
        }
        void checkAuthority() {
            executions.terminalAuthority(lease.projectId(),lease.id(),TerminalLease.State.ACTIVE,path -> {
                checkIdentity(path);return null;
            });
        }
        void begin() {
            writer = Thread.ofVirtual().name("workspace-terminal-writer").unstarted(() -> {
                try {
                    while (!stopping.get()) {
                        Command command = commands.poll(100,TimeUnit.MILLISECONDS);
                        if (command==null) continue;
                        checkAuthority();
                        if (stopping.get()) break;
                        if (command instanceof Input input) pty.write(input.bytes());
                        else if (command instanceof Resize resize) pty.resize(resize.size());
                    }
                } catch (IOException | RuntimeException failure) { stop(); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            });
            monitor = Thread.ofVirtual().name("workspace-terminal-monitor").unstarted(() -> {
                try {
                    while (!stopping.get()) {
                        ancestry.observe();
                        if (!pty.rootAlive()) break;
                        checkAuthority();
                        Thread.sleep(100);
                    }
                } catch (RuntimeException failure) { /* lost authority or unavailable identity */ }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                finally { stop(); }
            });
            writer.start();monitor.start();
        }
        void stop() {
            if (!stopping.compareAndSet(false,true)) return;
            commands.clear();
            if (writer!=null && writer!=Thread.currentThread()) writer.interrupt();
            if (monitor!=null && monitor!=Thread.currentThread()) monitor.interrupt();
            try { store.requireTerminalRecovery(lease.id(),Instant.now()); }
            finally { Thread.ofVirtual().name("workspace-terminal-cleanup").start(this::cleanup); }
        }
        void cleanup() {
            try {
                // Only already verified descendants may be signaled. An interactive shell can
                // detach/reparent children between observations: always retain manual recovery.
                var tree = ancestry;
                if (tree!=null) { tree.observe();tree.destroyDescendants(false);tree.destroyDescendants(true); }
                pty.close();
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
                while (tree!=null && !tree.descendantsStopped() && System.nanoTime()<deadline) {
                    tree.observe();tree.destroyDescendants(true);Thread.sleep(25);
                }
                if (writer!=null) writer.join(1000);
                if (monitor!=null) monitor.join(1000);
                // This receipt describes the owned root, streams and verified children only.
                // Any unobserved or uncertain descendants still require operator review.
                cleanupConfirmed=!pty.rootAlive()&&(tree==null||tree.descendantsStopped())
                        &&(writer==null||!writer.isAlive())&&(monitor==null||!monitor.isAlive());
            } catch (IOException | RuntimeException failure) { cleanupConfirmed=false; }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt();cleanupConfirmed=false; }
            finally { done=true; }
        }
    }

    @jakarta.annotation.PreDestroy
    @Override public synchronized void close() {
        closed=true;
        for (Live session : live.values()) session.stop();
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(12);
        while (live.values().stream().anyMatch(session -> !session.done) && System.nanoTime()<deadline) {
            try { Thread.sleep(25); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt();break; }
        }
    }
}
