package io.execvori.runtime.external;

import io.execvori.domain.Session;
import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Pattern;

/** Audited OpenCode 2.4.3 ACP v1 in explicitly selected account-free in-memory mode. */
public final class OpenCodeRuntime extends ExternalRuntime {
    private static final Pattern VERSION = Pattern.compile("(?:^|\\s)v?(2\\.4\\.3)(?:\\s|$)");
    private final boolean isolatedDatabaseSelected;
    private final Map<String, String> environment;
    private final Path home;
    public OpenCodeRuntime(ExternalOptions options) { this(options, System.getenv(), Path.of(System.getProperty("user.home"))); }
    OpenCodeRuntime(ExternalOptions options, Map<String, String> environment, Path home) {
        super("opencode", "OpenCode ACP", options);
        this.environment = Map.copyOf(environment); this.home = home;
        isolatedDatabaseSelected = ":memory:".equals(environment.get("OPENCODE_DB"));
    }
    void verifyWorkspace(Path workspace) throws java.io.IOException {
        OpenCodeAccountBoundary.verify(environment, home);
        OpenCodePreflight.verify(workspace, environment, home);
    }
    static boolean supportedPlatform() { return !System.getProperty("os.name", "").startsWith("Windows"); }
    void requireIsolatedDatabase() {
        if (!supportedPlatform()) throw new ProviderException("OpenCode 2.4.3 scoped execution is unsupported on Windows because its inherited path permission matching is not case-insensitive. No provider was launched.");
        if (!isolatedDatabaseSelected) throw new ProviderException("OpenCode shared-state execution is unsupported because its private server resumes unrelated scheduled work. Explicit operator OPENCODE_DB=:memory: and verified absence of stored accounts are required; no database or credentials were changed.");
    }
    @Override io.execvori.runtime.spi.RuntimeAvailability authenticateStatus() throws java.io.IOException {
        if (!supportedPlatform()) return new io.execvori.runtime.spi.RuntimeAvailability(id, false, version,
                "OpenCode 2.4.3 scoped execution is unsupported on Windows: inherited file permission rules cannot be verified with the required case-insensitive semantics.");
        if (!isolatedDatabaseSelected) return new io.execvori.runtime.spi.RuntimeAvailability(id, false, version,
                "OpenCode requires explicit operator OPENCODE_DB=:memory: and no stored account. Shared database execution and cached OAuth are unsupported; no database or credentials were changed.");
        try { OpenCodeAccountBoundary.verify(environment, home); }
        catch (java.io.IOException unsupported) {
            return new io.execvori.runtime.spi.RuntimeAvailability(id, false, version, unsupported.getMessage());
        }
        return new io.execvori.runtime.spi.RuntimeAvailability(id, true, version,
                "OpenCode isolated in-memory mode selected and no stored account found. Model access and scoped protocol safety are checked at run startup; shared-account OAuth is unsupported.");
    }
    @Override boolean supportsImageInput() { return true; }
    @Override String parseVersion(String output) { var match = VERSION.matcher(output); return match.find() ? match.group(1) : null; }
    @Override ExternalSession newSession(Path workspace, Session metadata) { return new OpenCodeSession(this, workspace, metadata); }
}
