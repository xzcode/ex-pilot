package io.execvori.runtime.external;

import com.fasterxml.jackson.databind.JsonNode;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.RuntimeAvailability;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Pattern;

/** Claude's SDK NDJSON/control protocol, with an enforced fail-closed PreToolUse hook. */
public final class ClaudeCodeRuntime extends ExternalRuntime {
    private static final Pattern VERSION = Pattern.compile("(?:^|\\s)(2\\.1\\.332)(?:\\s|$)");
    private final Map<String, String> environment;
    private final Path home;
    public ClaudeCodeRuntime(ExternalOptions options) { this(options, System.getenv(), Path.of(System.getProperty("user.home"))); }
    ClaudeCodeRuntime(ExternalOptions options, Map<String, String> environment, Path home) {
        super("claude-code", "Claude Code", options);
        this.environment = Map.copyOf(environment); this.home = home;
    }
    void verifyWorkspace(Path workspace) throws IOException { ClaudePreflight.verify(workspace, environment, home); }
    @Override boolean supportsImageInput() { return true; }
    @Override String parseVersion(String output) { var match = VERSION.matcher(output); return match.find() ? match.group(1) : null; }
    static boolean supportedFilesystem() { return java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("unix"); }
    void requireSupportedFilesystem() {
        if (!supportedFilesystem()) throw new ProviderException("Claude scoped execution requires verifiable Unix hard-link metadata; this filesystem/platform is unsupported.");
    }
    @Override RuntimeAvailability authenticateStatus() throws IOException, InterruptedException {
        if (!supportedFilesystem())
            return new RuntimeAvailability(id, false, version, "Claude scoped execution requires verifiable Unix hard-link metadata; this filesystem/platform is unsupported.");
        Probe auth = probe(command("auth", "status"), null, options.startupTimeout());
        JsonNode status;
        try { status = JsonProcess.JSON.readTree(auth.output()); }
        catch (IOException invalid) { return new RuntimeAvailability(id, false, version, "Claude authentication status was not recognized."); }
        boolean available = auth.exitCode() == 0 && status != null && status.path("loggedIn").asBoolean(false);
        return new RuntimeAvailability(id, available, version, available
                ? "Claude local authentication is available; model access and fail-closed hook support are checked at execution."
                : "Claude has no usable local authentication. Sign in using the official Claude CLI.");
    }
    @Override ExternalSession newSession(Path workspace, Session metadata) { return new ClaudeCodeSession(this, workspace, metadata); }
}
