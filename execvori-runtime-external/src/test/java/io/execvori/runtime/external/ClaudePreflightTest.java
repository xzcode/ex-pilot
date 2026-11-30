package io.execvori.runtime.external;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ClaudePreflightTest {
    @TempDir Path temporary;

    private Path directory(String prefix) throws IOException {
        return Files.createTempDirectory(temporary, prefix).toRealPath();
    }

    private void verify(Path workspace, Path home, Map<String, String> environment) throws IOException {
        ClaudePreflight.verify(workspace, environment, home);
    }

    @Test void permitsCleanDiscoveryWithoutOpeningOrChangingAccountAndManagedFiles() throws Exception {
        Path workspace = directory("repo-"), home = directory("home-");
        Files.createDirectory(workspace.resolve(".git"));
        Path config = Files.createDirectory(home.resolve(".claude"));
        Path credentials = Files.writeString(config.resolve(".credentials.json"), "do not read, parse, copy or report this");
        Path managed = Files.writeString(config.resolve("managed-settings.json"), "{\"permissions\":{\"deny\":[\"Write\"]}}");
        verify(workspace, home, Map.of());
        assertEquals("do not read, parse, copy or report this", Files.readString(credentials));
        assertEquals("{\"permissions\":{\"deny\":[\"Write\"]}}", Files.readString(managed));
        try (var entries = Files.list(config)) { assertEquals(2, entries.count()); }
    }

    @Test void rejectsEveryKnownProjectSourceInWorkspaceAndAncestorsWithoutParsingIt() throws Exception {
        for (String source : List.of(".claude/settings.json", ".claude/settings.local.json", "CLAUDE.md", "CLAUDE.local.md",
                ".claude/CLAUDE.md", ".claude/rules", "AGENTS.md", ".claude/AGENTS.md")) {
            for (boolean ancestor : List.of(false, true)) {
                Path parent = directory("parent-"), home = directory("home-");
                Path workspace = Files.createDirectory(parent.resolve("repo")).toRealPath();
                Path candidate = (ancestor ? parent : workspace).resolve(source);
                Files.createDirectories(candidate.getParent());
                if (source.endsWith("rules")) Files.createDirectory(candidate);
                else Files.writeString(candidate, "not JSON; @/outside/private-instruction");
                IOException failure = assertThrows(IOException.class, () -> verify(workspace, home, Map.of()));
                assertTrue(failure.getMessage().contains("optional setting or instruction"), failure::getMessage);
                assertTrue(Files.exists(candidate));
                if (Files.isRegularFile(candidate)) assertEquals("not JSON; @/outside/private-instruction", Files.readString(candidate));
                assertFalse(failure.getMessage().contains("/outside/private-instruction"));
            }
        }
    }

    @Test void checksNativeAndExplicitUserConfigurationWithoutScanningUnrelatedHomeFiles() throws Exception {
        for (boolean overridden : List.of(false, true)) {
            for (String source : List.of("settings.json", "settings.local.json", "CLAUDE.md", "CLAUDE.local.md", "rules")) {
                Path workspace = directory("repo-"), home = directory("home-"), other = directory("config-");
                Path nativeConfig = Files.createDirectory(home.resolve(".claude"));
                Files.writeString(home.resolve("unrelated-private-file"), "do not inspect this");
                Map<String, String> env = overridden ? Map.of("CLAUDE_CONFIG_DIR", other.toString()) : Map.of();
                verify(workspace, home, env);
                Path sourcePath = (overridden ? other : nativeConfig).resolve(source);
                Files.createDirectory(sourcePath); // Presence is sufficient, including malformed types.
                assertThrows(IOException.class, () -> verify(workspace, home, env));
                assertTrue(Files.isDirectory(sourcePath));
            }
        }
        Path workspace = directory("repo-"), home = directory("home-"), override = directory("override-");
        Files.createDirectories(home.resolve(".claude"));
        Files.writeString(home.resolve(".claude/settings.json"), "a default source must not disappear behind an override");
        assertThrows(IOException.class, () -> verify(workspace, home, Map.of("CLAUDE_CONFIG_DIR", override.toString())));
    }

    @Test void rejectsLinkedSourcesAndDanglingLinkedParentsWithoutFollowingThem() throws Exception {
        Path workspace = directory("repo-"), home = directory("home-"), external = directory("external-");
        Path externalSettings = Files.writeString(external.resolve("settings.json"), "outside deny policy");
        Path config = workspace.resolve(".claude");
        boolean symlinks = true;
        try { Files.createSymbolicLink(config, external); }
        catch (UnsupportedOperationException | java.nio.file.FileSystemException unsupported) { symlinks = false; }
        assumeTrue(symlinks, "Symbolic links are unavailable on this test host");
        assertThrows(IOException.class, () -> verify(workspace, home, Map.of()));
        assertEquals("outside deny policy", Files.readString(externalSettings));
        Files.delete(config);
        Files.createSymbolicLink(config, temporary.resolve("missing-target"));
        assertThrows(IOException.class, () -> verify(workspace, home, Map.of()));
        assertTrue(Files.isSymbolicLink(config));
    }

    @Test void rejectsGitIndirectionBecauseMainCheckoutPolicyCannotBeProvedFromMetadata() throws Exception {
        Path workspace = directory("repo-"), home = directory("home-");
        Path git = Files.writeString(workspace.resolve(".git"), "gitdir: /outside/main/.git/worktrees/branch\n");
        IOException failure = assertThrows(IOException.class, () -> verify(workspace, home, Map.of()));
        assertTrue(failure.getMessage().contains("indirect Git"));
        assertFalse(failure.getMessage().contains("/outside/main"));
        assertEquals("gitdir: /outside/main/.git/worktrees/branch\n", Files.readString(git));
        Files.delete(git);
        Files.createDirectory(git);
        Files.writeString(git.resolve("commondir"), "../external");
        assertThrows(IOException.class, () -> verify(workspace, home, Map.of()));
        Files.delete(git.resolve("commondir"));
        for (String variable : List.of("GIT_DIR", "GIT_COMMON_DIR", "GIT_WORK_TREE"))
            assertThrows(IOException.class, () -> verify(workspace, home, Map.of(variable, "/outside")));
    }

    @Test void checksNestedInstructionSourcesAtTheFileBoundaryWithoutRecursingThroughUnrelatedDirectories() throws Exception {
        Path workspace = directory("repo-"), home = directory("home-");
        Path nested = Files.createDirectories(workspace.resolve("src/component"));
        Path file = Files.writeString(nested.resolve("code.txt"), "sample");
        Path unrelated = Files.createDirectory(workspace.resolve("unrelated"));
        Files.writeString(unrelated.resolve("CLAUDE.md"), "unrelated source is never loaded for this file");
        verify(workspace, home, Map.of());
        ClaudePreflight.verifyFileSources(workspace, file);
        Files.writeString(workspace.resolve("src/CLAUDE.md"), "would be silently omitted during this read");
        assertThrows(IOException.class, () -> ClaudePreflight.verifyFileSources(workspace, file));
        assertThrows(IOException.class, () -> ClaudePreflight.verifyFileSources(workspace, home.resolve("outside.txt")));
    }

    @Test void rejectsAmbiguousDiscoveryRootsAndNonCanonicalWorkspacePaths() throws Exception {
        Path workspace = directory("repo-"), home = directory("home-");
        for (String value : List.of("", "relative-config", "~/.claude", "bad\u0000path"))
            assertThrows(IOException.class, () -> verify(workspace, home, Map.of("CLAUDE_CONFIG_DIR", value)));
        String nativeVariable = System.getProperty("os.name", "").startsWith("Windows") ? "USERPROFILE" : "HOME";
        assertThrows(IOException.class, () -> verify(workspace, home, Map.of(nativeVariable, "relative-home")));
        assertThrows(IOException.class, () -> verify(workspace.resolve("."), home, Map.of()));
    }
}
