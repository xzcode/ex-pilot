package io.execvori.server;

import java.io.IOException;
import java.io.InputStream;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.stereotype.Component;

/** Optional native-shell ownership: the parent owns stdin; EOF closes this server normally. */
@Component
@ConditionalOnProperty(name = "execvori.desktop.enabled", havingValue = "true")
final class DesktopLifecycle implements ApplicationListener<ApplicationReadyEvent> {
    private final ConfigurableApplicationContext context;

    DesktopLifecycle(ConfigurableApplicationContext context) {
        this.context = context;
    }

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        if (event.getApplicationContext() != context) {
            return;
        }
        if (!(context instanceof WebServerApplicationContext web)) {
            throw new IllegalStateException("Desktop ownership requires a local web server");
        }
        System.out.printf("EXECVORI_DESKTOP_READY={\"port\":%d,\"pid\":%d}%n",
                web.getWebServer().getPort(), ProcessHandle.current().pid());
        System.out.flush();
        Thread.ofPlatform().name("execvori-desktop-parent").daemon(true).start(() ->
                awaitParentDisconnect(System.in, () -> System.exit(SpringApplication.exit(context))));
    }

    static void awaitParentDisconnect(InputStream input, Runnable shutdown) {
        try {
            while (input.read() != -1) {
                // No commands or credentials travel over this pipe. Only ownership matters.
            }
        } catch (IOException disconnected) {
            // A broken parent pipe has the same ownership semantics as EOF.
        } finally {
            shutdown.run();
        }
    }
}
