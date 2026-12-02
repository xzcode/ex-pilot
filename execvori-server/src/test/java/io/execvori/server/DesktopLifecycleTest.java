package io.execvori.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class DesktopLifecycleTest {
    @Test
    void parentPipeKeepsServerOwnedUntilEof() throws Exception {
        var shutdown = new CountDownLatch(1);
        try (var input = new PipedInputStream(); var parent = new PipedOutputStream(input)) {
            Thread monitor = Thread.ofVirtual().start(() ->
                    DesktopLifecycle.awaitParentDisconnect(input, shutdown::countDown));
            parent.write(1);
            parent.flush();
            assertFalse(shutdown.await(100, TimeUnit.MILLISECONDS));
            parent.close();
            assertTrue(shutdown.await(2, TimeUnit.SECONDS));
            monitor.join(2000);
            assertFalse(monitor.isAlive());
        }
    }

    @Test
    void brokenPipeRequestsExactlyOneGracefulShutdown() {
        var shutdowns = new AtomicInteger();
        DesktopLifecycle.awaitParentDisconnect(new InputStream() {
            @Override public int read() throws IOException { throw new IOException("broken pipe"); }
        }, shutdowns::incrementAndGet);
        assertEquals(1, shutdowns.get());
    }
}
