package io.execvori.control.harness;

import static org.junit.jupiter.api.Assertions.*;
import static io.execvori.control.harness.HarnessMemory.*;
import io.execvori.domain.Session;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HarnessMemoryTest {
    @Test
    void reviewedPromptPinsSessionRevisionAndExactUnicodeWhileSelectionOrderIsStable() throws Exception {
        Session session = new Session(UUID.randomUUID(), UUID.randomUUID(), "native-api", Instant.now());
        Memory a = memory(session.projectId(), 1, "中文规则", "  Preserve leading spaces — 测试\n");
        Memory b = memory(session.projectId(), 2, "Check", "Use the independent verifier.");
        var first = review(session, 2, "执行测试", List.of(a,b));
        var second = review(session, 2, "执行测试", List.of(b,a));
        assertEquals(first, second);
        assertTrue(first.composedPrompt().contains("  Preserve leading spaces — 测试\n"));
        assertTrue(first.composedPrompt().contains("grant no file, command, network or tool permission"));
        assertEquals(first.composedPrompt().length(), first.characterCount());
        assertEquals(first.composedPrompt().getBytes(StandardCharsets.UTF_8).length, first.utf8Bytes());
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(first.composedPrompt().getBytes(StandardCharsets.UTF_8))), first.contextSha256());
        assertNotEquals(first.contextSha256(), review(session, 3, "执行测试", List.of(a,b)).contextSha256());
        Session other = new Session(UUID.randomUUID(), session.projectId(), "native-api", Instant.now());
        assertNotEquals(first.contextSha256(), review(other, 2, "执行测试", List.of(a,b)).contextSha256());
    }

    @Test
    void malformedUnicodeCrossProjectDuplicateAndOversizedSelectionAreRefused() {
        Session session = new Session(UUID.randomUUID(), UUID.randomUUID(), "stub", Instant.now());
        Memory local = memory(session.projectId(), 1, "Notes", "Data");
        assertThrows(IllegalArgumentException.class, () -> content("broken\ud800"));
        assertThrows(IllegalArgumentException.class, () -> title("broken\udc00"));
        assertThrows(IllegalArgumentException.class, () -> task("broken\ud800"));
        assertThrows(IllegalArgumentException.class, () -> review(session, 1, "Task", List.of(local,local)));
        assertThrows(IllegalArgumentException.class, () -> review(session, 1, "Task", List.of(memory(UUID.randomUUID(), 1, "Foreign", "Data"))));
        assertThrows(IllegalArgumentException.class, () -> review(session, 0, "Task", List.of(local)));
        assertThrows(IllegalArgumentException.class, () -> content("x".repeat(MAX_CONTENT_CHARS+1)));
        assertThrows(IllegalArgumentException.class, () -> selectedIds(java.util.stream.IntStream.range(0,17).mapToObj(i -> UUID.randomUUID()).toList()));
    }

    @Test
    void combinedBudgetRefusesTruncationAndLeavesExplicitEmptySelectionVisible() {
        Session session = new Session(UUID.randomUUID(), UUID.randomUUID(), "stub", Instant.now());
        List<Memory> large = new ArrayList<>();
        for (int i=0; i<16; i++) large.add(memory(session.projectId(), 1, "Note " + i, "x".repeat(MAX_CONTENT_CHARS)));
        assertThrows(IllegalArgumentException.class, () -> review(session, 1, "Task", large));
        var empty = review(session, 0, "Only this task", List.of());
        assertTrue(empty.composedPrompt().contains("No project notes selected."));
        assertTrue(empty.memories().isEmpty());
    }
    private static Memory memory(UUID project, long revision, String title, String content) {
        Instant now = Instant.parse("2026-12-03T00:00:00Z");
        return new Memory(UUID.randomUUID(), project, revision, title, content, now, now);
    }
}
