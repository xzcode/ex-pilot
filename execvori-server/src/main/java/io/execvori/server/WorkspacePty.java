package io.execvori.server;

import com.pty4j.PtyProcess;
import com.pty4j.PtyProcessBuilder;
import com.pty4j.WinSize;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Private, byte-oriented native PTY transport for a single operator process.
 * No HTTP, Agent runtime, credential discovery, persistent transcript or implicit shell.
 * The owning service must reserve the workspace durably BEFORE calling start, and must
 * reconcile descendants/uncertain effects before releasing that reservation. Observing the
 * PTY root's exit is not proof that every descendant has stopped.
 */
final class WorkspacePty implements AutoCloseable {
    static final int MAX_INPUT_BYTES = 16 * 1024;
    static final int MAX_PAGE_BYTES = 64 * 1024;
    static final int OUTPUT_CAPACITY = 1024 * 1024;
    private final PtyProcess process;
    private final InputStream source;
    private final OutputStream sink;
    private final OutputWindow output = new OutputWindow(OUTPUT_CAPACITY);
    private final AtomicBoolean stopping = new AtomicBoolean();
    private final Thread reader;
    private final Object writes = new Object();
    private volatile boolean streamEnded;
    private volatile boolean readFailed;
    private boolean closed;

    record Size(int columns, int rows) {
        Size {
            if (columns < 2 || columns > 500 || rows < 2 || rows > 200)
                throw new IllegalArgumentException("Terminal size must be 2–500 columns and 2–200 rows");
        }
        WinSize nativeSize() { return new WinSize(columns, rows); }
    }

    record Snapshot(long offset, long nextOffset, long endOffset, boolean truncated,
                    byte[] bytes, Integer exitCode, boolean streamEnded, boolean readFailed) {
        Snapshot { bytes = bytes.clone(); }
        @Override public byte[] bytes() { return bytes.clone(); }
    }

    private WorkspacePty(PtyProcess process) {
        this.process = process;
        this.source = process.getInputStream();
        this.sink = process.getOutputStream();
        this.reader = Thread.ofVirtual().name("workspace-pty-reader").start(this::drain);
    }

    /**
     * Caller supplies a trusted, fixed absolute executable and explicit environment. Never use
     * request-derived executable paths or interpret a request string as a shell command here.
     * cwd must already be the authorized canonical workspace.
     */
    static WorkspacePty start(Path cwd, List<String> argv, Map<String, String> environment, Size size)
            throws IOException {
        Objects.requireNonNull(size);
        if (cwd == null || !cwd.isAbsolute() || !Files.isDirectory(cwd) || !cwd.equals(cwd.toRealPath()))
            throw new IllegalArgumentException("A canonical existing terminal directory is required");
        List<String> command = List.copyOf(argv);
        if (command.isEmpty() || !Path.of(command.getFirst()).isAbsolute()
                || !Files.isRegularFile(Path.of(command.getFirst())))
            throw new IllegalArgumentException("A fixed absolute terminal executable is required");
        if (command.stream().anyMatch(value -> value.indexOf(0) >= 0))
            throw new IllegalArgumentException("Invalid terminal arguments");
        Map<String, String> env = Map.copyOf(environment);
        PtyProcess process = new PtyProcessBuilder(command.toArray(String[]::new))
                .setDirectory(cwd.toString()).setEnvironment(env).setRedirectErrorStream(true)
                .setInitialColumns(size.columns()).setInitialRows(size.rows()).setUseWinConPty(true)
                .start();
        try {
            return new WorkspacePty(process);
        } catch (RuntimeException failure) {
            process.destroyForcibly();
            throw failure;
        }
    }

    long processId() { return process.pid(); }

    boolean rootAlive() { return process.isAlive(); }

    ProcessHandle rootHandle() throws IOException {
        if (!process.isAlive()) throw new IOException("Terminal exited before process identity was established");
        return ProcessHandle.of(process.pid()).filter(ProcessHandle::isAlive)
                .orElseThrow(() -> new IOException("Terminal process identity unavailable"));
    }

    io.execvori.runtime.spi.process.ProcessAncestry ancestry(ProcessHandle handle) {
        return new io.execvori.runtime.spi.process.ProcessAncestry(process, handle);
    }

    /** May block if the peer stops consuming input; the owning service must bound its I/O workers. */
    void write(byte[] bytes) throws IOException {
        Objects.requireNonNull(bytes);
        if (bytes.length == 0 || bytes.length > MAX_INPUT_BYTES)
            throw new IllegalArgumentException("Terminal input must contain 1–16384 bytes");
        byte[] copy = bytes.clone();
        synchronized (writes) {
            requireRunning();
            sink.write(copy);
            sink.flush();
        }
    }

    synchronized void resize(Size size) throws IOException {
        Objects.requireNonNull(size);
        requireRunning();
        process.setWinSize(size.nativeSize());
    }

    Snapshot read(long after, int limit) {
        OutputWindow.Page page = output.read(after, limit);
        return new Snapshot(page.offset(), page.nextOffset(), page.endOffset(), page.truncated(),
                page.bytes(), exitCode(), streamEnded, readFailed);
    }

    private Integer exitCode() {
        try { return process.exitValue(); }
        catch (IllegalThreadStateException running) { return null; }
    }

    private void requireRunning() throws IOException {
        if (stopping.get() || !process.isAlive()) throw new IOException("The terminal root is not running");
    }

    private void drain() {
        byte[] bytes = new byte[8192];
        try {
            for (int count; (count = source.read(bytes)) != -1;) {
                if (count > 0) output.append(bytes, count);
            }
        } catch (IOException failure) {
            // Some POSIX PTYs close with EIO instead of EOF. If the root is still alive, mark
            // the transport failure rather than misrepresenting a complete terminal transcript.
            if (!stopping.get() && process.isAlive()) readFailed = true;
        } finally {
            streamEnded = true;
        }
    }

    /** Stops/reaps the root and closes transport streams. Does NOT certify descendant cleanup. */
    @Override public synchronized void close() throws IOException {
        if (closed) return;
        stopping.set(true);
        boolean interrupted = false;
        IOException failure = null;
        try {
            if (process.isAlive()) {
                process.destroy();
                if (!process.waitFor(2, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    if (!process.waitFor(3, TimeUnit.SECONDS))
                        failure = new IOException("Terminal root exit remains unconfirmed");
                }
            }
        } catch (InterruptedException e) {
            interrupted = true;
            process.destroyForcibly();
            failure = new IOException("Terminal root cleanup was interrupted", e);
        } catch (RuntimeException e) {
            failure = new IOException("Terminal root cleanup failed", e);
        } finally {
            try { sink.close(); } catch (IOException e) { if (failure == null) failure = e; }
            try { source.close(); } catch (IOException e) { if (failure == null) failure = e; }
            try { reader.join(Duration.ofSeconds(2)); }
            catch (InterruptedException e) { interrupted = true; if (failure == null) failure = new IOException(e); }
            if (process.isAlive() || reader.isAlive()) {
                if (failure == null) failure = new IOException("Terminal transport cleanup remains unconfirmed");
            }
            closed = failure == null;
            if (interrupted) Thread.currentThread().interrupt();
        }
        if (failure != null) throw failure;
    }

    /** Byte cursors preserve split UTF-8 and ANSI control sequences without implicit decoding. */
    static final class OutputWindow {
        private final byte[] ring;
        private long end;
        OutputWindow(int capacity) {
            if (capacity < 1 || capacity > OUTPUT_CAPACITY) throw new IllegalArgumentException("Invalid output capacity");
            ring = new byte[capacity];
        }
        record Page(long offset, long nextOffset, long endOffset, boolean truncated, byte[] bytes) { }
        synchronized void append(byte[] bytes, int count) {
            if (count < 0 || count > bytes.length) throw new IllegalArgumentException("Invalid output count");
            int skip = Math.max(0, count - ring.length);
            for (int i = skip; i < count; i++) ring[(int)((end + i) % ring.length)] = bytes[i];
            end += count;
        }
        synchronized Page read(long after, int limit) {
            if (after < 0 || after > end || limit < 1 || limit > MAX_PAGE_BYTES)
                throw new IllegalArgumentException("Invalid terminal output cursor or page size");
            long first = Math.max(0, end - ring.length);
            long offset = Math.max(first, after);
            int count = (int)Math.min(limit, end - offset);
            byte[] page = new byte[count];
            for (int i = 0; i < count; i++) page[i] = ring[(int)((offset + i) % ring.length)];
            return new Page(offset, offset + count, end, after < first, page);
        }
    }
}
