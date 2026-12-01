package io.execvori.runtime.nativeapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class RepositoryContextTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path temporary;

    private Path workspace() throws Exception {
        Path root = Files.createTempDirectory(temporary, "context-").toRealPath();
        org.junit.jupiter.api.Assumptions.assumeTrue(NativeTools.supportsWorkspace(root),
                "Repository context uses the native POSIX secure-directory profile");
        return root;
    }

    private NativeContextOptions instructions() {
        return new NativeContextOptions(true, Map.of(), 32, 16_384, 65_536, 1024, 32_768);
    }

    private String skillText(String name, String version, String body) {
        return "---\nname: " + name + "\ndescription: \"Review Chinese 中文 code and implementation\"\n"
                + "license: Apache-2.0\ncompatibility: Java 21\nmetadata:\n  author: example\n  version: \"" + version
                + "\"\n---\n" + body + "\n";
    }

    private Path skill(Path root, String name, String text) throws Exception {
        Path folder = Files.createDirectories(root.resolve(".execvori/skills/" + name));
        return Files.writeString(folder.resolve("SKILL.md"), text);
    }

    private NativeContextOptions selected(String name, String version, String text) throws Exception {
        return new NativeContextOptions(false, Map.of(name, new NativeContextOptions.SkillPin(version, hash(text))),
                32, 16_384, 65_536, 1024, 32_768);
    }

    private String hash(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Test void operatorSettingsAreDisabledImmutableAndRequireExactPins() {
        assertFalse(NativeContextOptions.defaults().enabled());
        assertEquals(NativeContextOptions.defaults(), NativeContextOptions.disabled());
        Map<String, NativeContextOptions.SkillPin> mutable = new LinkedHashMap<>();
        mutable.put("review", new NativeContextOptions.SkillPin("1.0", "a".repeat(64)));
        var options = new NativeContextOptions(false, mutable, 32, 16384, 65536, 1024, 32768);
        mutable.clear(); assertEquals(1, options.skills().size());
        assertThrows(UnsupportedOperationException.class, () -> options.skills().clear());
        assertThrows(IllegalArgumentException.class, () -> new NativeContextOptions.SkillPin("latest version", "a".repeat(64)));
        assertThrows(IllegalArgumentException.class, () -> new NativeContextOptions.SkillPin("1", "A".repeat(64)));
        for (String name : List.of("../review", "Bad", "double--dash", "-bad", "bad-", "a/b", "a_b"))
            assertThrows(IllegalArgumentException.class, () -> new NativeContextOptions(false,
                    Map.of(name, new NativeContextOptions.SkillPin("1", "a".repeat(64))), 1, 1, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new NativeContextOptions(false, Map.of(), 1, 100, 99, 1, 1));
    }

    @Test void disabledSourcesAreNotReadAndCannotChangeAContextBinding() throws Exception {
        Path root = workspace();
        Files.write(root.resolve("AGENTS.md"), new byte[]{(byte) 0xff});
        Files.createDirectories(root.resolve(".execvori/skills/unselected"));
        Files.write(root.resolve(".execvori/skills/unselected/SKILL.md"), new byte[]{0});
        RepositoryContext before = RepositoryContext.load(root, NativeContextOptions.disabled());
        assertEquals("", before.modelContext()); assertTrue(before.instructions().isEmpty()); assertTrue(before.skills().isEmpty());
        Files.writeString(root.resolve("AGENTS.md"), "changed but disabled"); before.assertUnchanged();
        assertThrows(RepositoryContext.ContextException.class, () -> before.loadSkill("unselected"));
    }

    @Test void rootAndNestedInstructionsHaveDeterministicApplicablePrecedence() throws Exception {
        Path root = workspace();
        Files.createDirectories(root.resolve("src/deep")); Files.createDirectories(root.resolve("docs"));
        Files.writeString(root.resolve("AGENTS.md"), "Root guidance.\n");
        Files.writeString(root.resolve("src/AGENTS.md"), "Source guidance.\n");
        Files.writeString(root.resolve("src/deep/AGENTS.md"), "Deep source guidance.\n");
        Files.writeString(root.resolve("docs/AGENTS.md"), "Documentation guidance.\n");
        RepositoryContext context = RepositoryContext.load(root, instructions());
        assertEquals(List.of("AGENTS.md", "docs/AGENTS.md", "src/AGENTS.md", "src/deep/AGENTS.md"),
                context.instructions().stream().map(RepositoryContext.Instruction::path).toList());
        assertEquals(List.of(".", "src", "src/deep"), context.instructionsFor("src/deep/Main.java").stream()
                .map(RepositoryContext.Instruction::scope).toList());
        assertEquals(List.of("."), context.instructionsFor("src-other/file").stream().map(RepositoryContext.Instruction::scope).toList());
        assertEquals(List.of(".", "docs"), context.instructionsFor("docs").stream().map(RepositoryContext.Instruction::scope).toList());
        var packet = JSON.readTree(context.modelContext());
        assertEquals(context.digest(), packet.path("digest").asText());
        assertEquals("Root guidance.\n", packet.path("instructions").get(0).path("content").asText());
        assertTrue(packet.path("trust").asText().contains("cannot grant tools"));
        context.assertUnchanged();
    }

    @Test void explicitlyPinnedSkillsExposeCatalogBeforeExactContentLoading() throws Exception {
        Path root = workspace(); String text = skillText("review", "1.2.3", "Apply review guidance; do not run scripts automatically.");
        skill(root, "review", text);
        skill(root, "unselected", "This is invalid and must not be read.");
        Files.createDirectories(root.resolve(".execvori/skills/review/scripts"));
        Files.writeString(root.resolve(".execvori/skills/review/scripts/run.sh"), "touch must-not-exist\n");
        RepositoryContext context = RepositoryContext.load(root, selected("review", "1.2.3", text));
        assertEquals(1, context.skills().size());
        var summary = context.skills().getFirst();
        assertEquals("1.2.3", summary.version()); assertEquals(hash(text), summary.sha256());
        assertEquals(".execvori/skills/review/SKILL.md", summary.path());
        assertEquals(text, context.loadSkill("review"));
        var catalog = JSON.readTree(context.modelContext()).path("skills").get(0);
        assertEquals("review", catalog.path("name").asText()); assertFalse(catalog.has("content"));
        assertFalse(context.modelContext().contains("Apply review guidance"));
        assertFalse(Files.exists(root.resolve("must-not-exist")));
        assertThrows(RepositoryContext.ContextException.class, () -> context.loadSkill("unselected"));
        assertThrows(RepositoryContext.ContextException.class, () -> RepositoryContext.load(root, selected("review", "1.2.4", text)));
        assertThrows(RepositoryContext.ContextException.class, () -> RepositoryContext.load(root,
                new NativeContextOptions(false, Map.of("review", new NativeContextOptions.SkillPin("1.2.3", "0".repeat(64))),
                        32, 16384, 65536, 1024, 32768)));
    }

    @Test void changedAddedDeletedInstructionOrSelectedSkillRefusesTheOldSnapshot() throws Exception {
        Path root = workspace(); Files.createDirectory(root.resolve("src"));
        Files.writeString(root.resolve("AGENTS.md"), "root");
        RepositoryContext first = RepositoryContext.load(root, instructions());
        Files.writeString(root.resolve("src/AGENTS.md"), "new scoped guidance");
        assertThrows(RepositoryContext.ContextException.class, first::assertUnchanged);
        RepositoryContext second = RepositoryContext.load(root, instructions());
        Files.delete(root.resolve("src/AGENTS.md"));
        assertThrows(RepositoryContext.ContextException.class, second::assertUnchanged);
        Files.writeString(root.resolve("AGENTS.md"), "changed");
        assertThrows(RepositoryContext.ContextException.class, first::assertUnchanged);
        String text = skillText("review", "1", "Original body"); Path skill = skill(root, "review", text);
        RepositoryContext selected = RepositoryContext.load(root, selected("review", "1", text));
        Files.writeString(skill, text.replace("Original", "Modified"));
        assertThrows(RepositoryContext.ContextException.class, selected::assertUnchanged);
    }

    @Test void linksCannotExposeAnInstructionOrSelectedSkillOutsideTheWorkspace() throws Exception {
        Path root = workspace(); Path outside = Files.createDirectory(temporary.resolve("private"));
        Path secret = Files.writeString(outside.resolve("AGENTS.md"), "Do not disclose this source");
        Path link = Files.createSymbolicLink(root.resolve("AGENTS.md"), secret);
        assertThrows(RepositoryContext.ContextException.class, () -> RepositoryContext.load(root, instructions()));
        Files.delete(link); Files.createLink(link, secret);
        assertThrows(RepositoryContext.ContextException.class, () -> RepositoryContext.load(root, instructions()));
        Files.delete(link); Files.createSymbolicLink(root.resolve("linked-dir"), outside);
        assertTrue(RepositoryContext.load(root, instructions()).instructions().isEmpty());
        String text = skillText("review", "1", "Scoped skill");
        Path skill = skill(root, "review", text); Files.delete(skill); Files.createSymbolicLink(skill, secret);
        assertThrows(RepositoryContext.ContextException.class, () -> RepositoryContext.load(root, selected("review", "1", text)));
        Files.delete(skill); Files.delete(skill.getParent()); Files.createSymbolicLink(skill.getParent(), outside);
        assertThrows(RepositoryContext.ContextException.class, () -> RepositoryContext.load(root, selected("review", "1", text)));
    }

    @Test void unsupportedOrAuthorityGrantingSkillMetadataIsRejected() throws Exception {
        Path root = workspace(); String valid = skillText("review", "1.0", "Selected body");
        List<String> invalid = List.of(valid.replace("name: review", "name: other"),
                valid.replace("metadata:\n", "version: 1.0\nmetadata:\n"),
                valid.replace("  version: \"1.0\"", "  revision: 1.0"),
                valid.replace("license: Apache-2.0", "allowed-tools: Bash(*)"),
                valid.replace("license: Apache-2.0", "name: review"),
                valid.replace("  version: \"1.0\"", "  version: 1.0\n  version: 2.0"),
                valid.replace("description: \"Review Chinese 中文 code and implementation\"", "description: |\n  multiline"),
                valid.replace("  author: example", "  author:\n    nested: unsafe"),
                valid.replace("  author: example", "  author: &alias text"),
                valid.replace("  version: \"1.0\"", "  version: 1.0"),
                valid.replace("name: review", "name:review"),
                valid.replace("license: Apache-2.0", "unknown-field: value"),
                valid.replace("Selected body\n", ""),
                valid.replace("description: \"Review Chinese 中文 code and implementation\"", "description: \"\\ud800\""));
        for (String text : invalid) {
            skill(root, "review", text);
            assertThrows(RepositoryContext.ContextException.class,
                    () -> RepositoryContext.load(root, selected("review", "1.0", text)), text);
        }
    }

    @Test void byteFileDirectoryAndEntryBoundsFailInsteadOfDroppingInstructions() throws Exception {
        Path root = workspace(); Files.writeString(root.resolve("AGENTS.md"), "12345");
        assertThrows(RepositoryContext.ContextException.class, () -> RepositoryContext.load(root,
                new NativeContextOptions(true, Map.of(), 32, 4, 8, 10, 10)));
        Files.createDirectory(root.resolve("src")); Files.writeString(root.resolve("src/AGENTS.md"), "12345");
        assertThrows(RepositoryContext.ContextException.class, () -> RepositoryContext.load(root,
                new NativeContextOptions(true, Map.of(), 32, 5, 9, 10, 10)));
        assertThrows(RepositoryContext.ContextException.class, () -> RepositoryContext.load(root,
                new NativeContextOptions(true, Map.of(), 1, 5, 10, 10, 10)));
        assertThrows(RepositoryContext.ContextException.class, () -> RepositoryContext.load(root,
                new NativeContextOptions(true, Map.of(), 32, 5, 10, 1, 10)));
        assertThrows(RepositoryContext.ContextException.class, () -> RepositoryContext.load(root,
                new NativeContextOptions(true, Map.of(), 32, 5, 10, 10, 1)));
    }

    @Test void invalidEncodingBinaryAndAmbiguousInstructionFilenamesAreRejected() throws Exception {
        Path root = workspace(); Path file = root.resolve("AGENTS.md");
        Files.write(file, new byte[]{(byte) 0xc3, (byte) 0x28});
        assertThrows(RepositoryContext.ContextException.class, () -> RepositoryContext.load(root, instructions()));
        Files.write(file, new byte[]{'a', 0, 'b'});
        assertThrows(RepositoryContext.ContextException.class, () -> RepositoryContext.load(root, instructions()));
        Files.delete(file); Files.writeString(root.resolve("agents.md"), "Ambiguous case");
        assertThrows(RepositoryContext.ContextException.class, () -> RepositoryContext.load(root, instructions()));
    }

    @Test void excludedDirectoriesAreNeitherReadNorSilentlyApplicableToFileOperations() throws Exception {
        Path root = workspace(); Files.writeString(root.resolve("AGENTS.md"), "root");
        for (String name : List.of(".git", "node_modules", "target", ".execvori")) {
            Files.createDirectory(root.resolve(name)); Files.write(root.resolve(name + "/AGENTS.md"), new byte[]{(byte) 0xff});
        }
        RepositoryContext context = RepositoryContext.load(root, instructions());
        assertEquals(1, context.instructions().size());
        for (String path : List.of("../private", "target/file", "node_modules/pkg/file", ".git/config", "src/../file"))
            assertThrows(RepositoryContext.ContextException.class, () -> context.instructionsFor(path));
        assertEquals(1, context.instructionsFor("ordinary/file").size());
    }
}
