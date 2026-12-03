package io.execvori.control;

import static org.junit.jupiter.api.Assertions.*;
import io.execvori.domain.WorkflowNodeInput;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WorkflowPlanTest {
    @Test void acceptsExactStructuredUnicodeTasksAndValidatesAllDependencies() {
        var draft = WorkflowPlanParser.parse("""
                {"name":"协作 🧪","nodes":[{"key":"read","prompt":"Review \\"quoted\\" source","dependsOn":[]},
                {"key":"test","prompt":"Check the resulting behavior","dependsOn":["read"]}]}
                """);
        assertEquals("协作 🧪", draft.name());
        assertEquals(List.of("read"), draft.nodes().get(1).dependsOn());
    }

    @Test void refusesAuthorityFieldsDuplicateKeysCyclesAndMarkdownWrapping() {
        for (String invalid : List.of(
                "{\"name\":\"x\",\"name\":\"y\",\"nodes\":[]}",
                "{\"name\":\"x\",\"nodes\":[{\"key\":\"a\",\"prompt\":\"x\",\"dependsOn\":[],\"runtimeId\":\"native-api\"}]}",
                "{\"name\":\"x\",\"nodes\":[{\"key\":\"a\",\"prompt\":\"x\",\"dependsOn\":[\"b\"]},{\"key\":\"b\",\"prompt\":\"y\",\"dependsOn\":[\"a\"]}]}",
                "```json\n{\"name\":\"x\",\"nodes\":[]}\n```")) {
            assertThrows(IllegalArgumentException.class, () -> WorkflowPlanParser.parse(invalid));
        }
    }

    @Test void rejectsNonAsciiHexAndUnpairedSurrogatesInJsonStrings() {
        String prefix = "{\"name\":\"", suffix = "\",\"nodes\":[{\"key\":\"a\",\"prompt\":\"x\",\"dependsOn\":[]}]}";
        assertThrows(IllegalArgumentException.class, () -> WorkflowPlanParser.parse(prefix + "\\u１２３４" + suffix));
        assertThrows(IllegalArgumentException.class, () -> WorkflowPlanParser.parse(prefix + "\\uD800" + suffix));
        assertEquals("😀", WorkflowPlanParser.parse(prefix + "\\uD83D\\uDE00" + suffix).name());
    }

    @Test void exactReviewIdentityBindsSessionAndTaskAndRefusesUnsubmittableUtf8() {
        UUID project = UUID.randomUUID(), source = UUID.randomUUID(), session = UUID.randomUUID();
        var node = new WorkflowNodeInput("a", session, "Read source", "normal", List.of());
        WorkflowPlan plan = new WorkflowPlan(project, source, "a".repeat(64), "Plan", 1, null, List.of(node), List.of());
        assertThrows(IllegalArgumentException.class, () -> new WorkflowPlan(project, source, "a".repeat(64), "Plan", 1, plan.sha256(),
                List.of(new WorkflowNodeInput("a", UUID.randomUUID(), "Read source", "normal", List.of())), List.of()));
        String large = "文".repeat(16_384);
        assertThrows(IllegalArgumentException.class, () -> new WorkflowPlan(project, source, "a".repeat(64), "Plan", 1, null,
                List.of(new WorkflowNodeInput("a", session, large, "normal", List.of()),
                        new WorkflowNodeInput("b", UUID.randomUUID(), large, "normal", List.of())), List.of()));
    }
}
