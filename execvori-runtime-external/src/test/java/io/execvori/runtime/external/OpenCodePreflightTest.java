package io.execvori.runtime.external;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class OpenCodePreflightTest {
    @TempDir Path temporary;

    private Path directory(String prefix) throws IOException {
        return Files.createTempDirectory(temporary, prefix).toRealPath();
    }

    private void verify(Path workspace, Path home, Map<String, String> environment) throws IOException {
        OpenCodePreflight.verify(workspace, environment, home);
    }

    @Test void permitsAnOrdinaryWorkspaceAndItsRegularInstructionsWithoutChangingThem() throws Exception {
        Path workspace = directory("repo-"), home = directory("home-");
        Path instructions = workspace.resolve("AGENTS.md");
        Files.writeString(instructions, "Preserve the operator's policies.\n");
        Files.createDirectory(workspace.resolve(".git"));
        verify(workspace, home, Map.of());
        assertEquals("Preserve the operator's policies.\n", Files.readString(instructions));
    }

    @Test void rejectsProjectConfigurationInTheWorkspaceAndAboveTheGitRootWithoutRemovingIt() throws Exception {
        for (String name : List.of("opencode.json", "opencode.jsonc", ".opencode", ".agents")) {
            for (boolean ancestor : List.of(false, true)) {
                Path parent = directory("config-"), home = directory("home-");
                Path workspace = Files.createDirectory(parent.resolve("repo")).toRealPath();
                Path source = (ancestor ? parent : workspace).resolve(name);
                if (name.startsWith(".")) Files.createDirectory(source);
                else Files.writeString(source, "{\"permissions\":[{\"action\":\"*\",\"resource\":\"*\",\"effect\":\"deny\"}]}");
                IOException failure = assertThrows(IOException.class, () -> verify(workspace, home, Map.of()));
                assertTrue(failure.getMessage().contains("project configuration"), failure::getMessage);
                assertTrue(Files.exists(source));
            }
        }
    }

    @Test void rejectsAncestorInstructionsThatOpenCodeWouldDiscoverOutsideTheGrantedRoot() throws Exception {
        Path home = directory("home-"), parent = Files.createDirectory(home.resolve("projects"));
        Path workspace = Files.createDirectory(parent.resolve("repo")).toRealPath();
        Files.writeString(parent.resolve("AGENTS.md"), "Parent instructions must not be silently suppressed.");
        IOException failure = assertThrows(IOException.class, () -> verify(workspace, home, Map.of()));
        assertTrue(failure.getMessage().contains("outside the authorized workspace"));
        assertTrue(Files.exists(parent.resolve("AGENTS.md")));
    }

    @Test void rejectsAllSupportedGlobalInstructionLocationsAndKeepsProviderConfigurationIntact() throws Exception {
        for (String option : List.of("default", "XDG_CONFIG_HOME", "OPENCODE_CONFIG_DIR")) {
            Path workspace = directory("repo-"), home = directory("home-"), alternate = directory("config-");
            Map<String, String> environment = new HashMap<>();
            Path global = home.resolve(".config/opencode");
            if (option.equals("XDG_CONFIG_HOME")) { environment.put(option, alternate.toString()); global = alternate.resolve("opencode"); }
            if (option.equals("OPENCODE_CONFIG_DIR")) { environment.put(option, alternate.toString()); global = alternate; }
            Files.createDirectories(global);
            Path config = global.resolve("opencode.json"), instructions = global.resolve("AGENTS.md");
            Files.writeString(config, "{\"model\":\"operator/model\"}");
            verify(workspace, home, environment); // Ordinary provider configuration is not opened or rewritten.
            Files.writeString(instructions, "External global instructions.");
            assertThrows(IOException.class, () -> verify(workspace, home, environment));
            assertEquals("{\"model\":\"operator/model\"}", Files.readString(config));
            assertTrue(Files.exists(instructions));
        }
    }

    @Test void rejectsNonRegularInstructionsAndSymlinksIncludingSymlinkedParents() throws Exception {
        Path workspace = directory("repo-"), home = directory("home-");
        Path instructions = Files.createDirectory(workspace.resolve("AGENTS.md"));
        assertThrows(IOException.class, () -> verify(workspace, home, Map.of()));
        Files.delete(instructions);

        Path external = directory("external-");
        Path externalFile = Files.writeString(external.resolve("AGENTS.md"), "Never follow this symlink.");
        boolean symlinks = true;
        try { Files.createSymbolicLink(instructions, externalFile); }
        catch (UnsupportedOperationException | java.nio.file.FileSystemException unsupported) { symlinks = false; }
        assumeTrue(symlinks, "Symbolic links are unavailable on this test host");
        assertThrows(IOException.class, () -> verify(workspace, home, Map.of()));
        Files.delete(instructions);

        Path linkedDirectory = workspace.resolve("instructions");
        Files.createSymbolicLink(linkedDirectory, external);
        assertThrows(IOException.class, () -> verify(workspace, home,
                Map.of("OPENCODE_CONFIG_DIR", linkedDirectory.toString())));
        assertEquals("Never follow this symlink.", Files.readString(externalFile));
    }

    @Test void acceptsACanonicalGlobalInstructionInsideTheGrantButRejectsProtectedMetadata() throws Exception {
        Path workspace = directory("repo-"), home = directory("home-");
        Path global = Files.createDirectory(workspace.resolve("instructions"));
        Files.writeString(global.resolve("AGENTS.md"), "Scoped global instructions.");
        verify(workspace, home, Map.of("OPENCODE_CONFIG_DIR", global.toString()));
        Path metadata = Files.createDirectory(workspace.resolve(".git"));
        Files.writeString(metadata.resolve("AGENTS.md"), "Protected metadata must stay inaccessible.");
        assertThrows(IOException.class, () -> verify(workspace, home,
                Map.of("OPENCODE_CONFIG_DIR", metadata.toString())));
    }

    @Test void honorsInstructionHomeOverrideSeparatelyFromTheGlobalConfigRoot() throws Exception {
        Path nativeHome = directory("home-"), overriddenHome = directory("test-home-");
        Path workspace = Files.createDirectory(overriddenHome.resolve("repo")).toRealPath();
        Files.writeString(overriddenHome.resolve("AGENTS.md"), "An inherited instruction is outside this workspace.");
        assertThrows(IOException.class, () -> verify(workspace, nativeHome,
                Map.of("OPENCODE_TEST_HOME", overriddenHome.toString())));
    }

    @Test void canonicalizesTheInstructionHomeBeforeChoosingTheAncestorWalk() throws Exception {
        Path actualHome = directory("actual-home-"), fallbackHome = directory("fallback-home-");
        Path workspace = Files.createDirectory(actualHome.resolve("repo")).toRealPath();
        Files.writeString(actualHome.resolve("AGENTS.md"), "Outside instructions through a home alias.");
        Path alias = temporary.resolve("home-alias");
        boolean symlinks = true;
        try { Files.createSymbolicLink(alias, actualHome); }
        catch (UnsupportedOperationException | java.nio.file.FileSystemException unsupported) { symlinks = false; }
        assumeTrue(symlinks, "Symbolic links are unavailable on this test host");
        assertThrows(IOException.class, () -> verify(workspace, fallbackHome,
                Map.of("OPENCODE_TEST_HOME", alias.toString())));
    }
}
