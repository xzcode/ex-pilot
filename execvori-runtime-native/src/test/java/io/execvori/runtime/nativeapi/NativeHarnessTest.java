package io.execvori.runtime.nativeapi;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class NativeHarnessTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void plansAreRevisionCheckedModelReportsWithStrictBoundedSteps() throws Exception {
        NativeHarness harness = new NativeHarness(NativeHarness.empty());
        var first = plan("first", 0, "IN_PROGRESS");
        assertFalse(harness.updatePlan(first).error());
        assertEquals(1, harness.plan.revision());
        assertTrue(JSON.readTree(harness.planJson()).path("modelReported").asBoolean());
        assertTrue(harness.updatePlan(first).error());
        assertEquals("IN_PROGRESS", harness.plan.steps().getFirst().status());
        assertFalse(harness.updatePlan(plan("finish", 1, "COMPLETED")).error());
        assertEquals(2, harness.plan.revision());
        assertEquals("COMPLETED", harness.plan.steps().getFirst().status());

        String valid = first.arguments();
        for (String invalid : List.of(valid.replace("\"revision\":0", "\"revision\":0.5"),
                valid.replace("\"revision\":0", "\"revision\":\"0\""), valid.replace("\"steps\":", "\"extra\":true,\"steps\":"),
                valid.replace("IN_PROGRESS", "VERIFIED"), valid.replace("Inspect fixture", "x".repeat(257)),
                "{\"revision\":0,\"steps\":[]}",
                "{\"revision\":0,\"steps\":[{\"id\":\"one\",\"title\":\"One\",\"status\":\"IN_PROGRESS\"},"
                        + "{\"id\":\"two\",\"title\":\"Two\",\"status\":\"IN_PROGRESS\"}]}",
                "{\"revision\":0,\"steps\":[{\"id\":\"same\",\"title\":\"One\",\"status\":\"PENDING\"},"
                        + "{\"id\":\"same\",\"title\":\"Two\",\"status\":\"PENDING\"}]}"))
            assertThrows(NativeTools.ToolException.class, () -> NativeHarness.proposal(new NativeModel.ToolCall("invalid", "update_plan", invalid)));
        assertEquals(2, harness.plan.revision(), "Invalid proposals cannot change the saved plan");
    }

    @Test void v3RetainsPlanAndFeedbackWhileRejectingOldAndCorruptCheckpoints() throws Exception {
        NativeOptions options = options(262_144);
        NativeContext context = NativeContext.fresh("Preserve the reviewed task.", "binding", options);
        NativeModel.ToolCall call = plan("plan", 0, "IN_PROGRESS");
        complete(context, call, context.harness.updatePlan(call));
        NativeModel.ToolCall invalid = new NativeModel.ToolCall("bad", "read_file", "{\"path\":\"a\",\"extra\":true}");
        context.harness.rejected(List.of(invalid));
        context.harness.failed("PREFLIGHT_REJECTED", invalid, "Unsupported field");
        complete(context, invalid, new NativeTools.ToolResult(NativeHarness.PREFLIGHT_REFUSAL + "Unsupported field", true, null, false));
        var checkpoint = context.checkpoint(123);
        assertEquals("execvori-native-v3", checkpoint.format());
        NativeContext restored = NativeContext.restore(checkpoint.content(), "binding", options);
        assertEquals(1, restored.harness.plan.revision());
        assertEquals(1, restored.harness.attempts);
        assertTrue(restored.harness.correctionPending);
        assertTrue(restored.harness.isRejected(invalid));
        assertEquals(context.completedTools, restored.completedTools);
        assertEquals(context.totalTokens, restored.totalTokens);
        assertEquals(123, restored.elapsedNanos);
        assertTrue(restored.messages().stream().anyMatch(message -> message.content().contains("Current task plan:")));

        ObjectNode old = (ObjectNode) JSON.readTree(checkpoint.content());
        old.put("version", 2); old.remove("harness");
        assertThrows(NativeModelException.class, () -> NativeContext.restore(old.toString(), "binding", options));
        for (String field : List.of("attempts", "revision")) {
            ObjectNode corrupt = (ObjectNode) JSON.readTree(checkpoint.content());
            ObjectNode target = (ObjectNode) corrupt.path("harness");
            if (field.equals("revision")) target = (ObjectNode) target.path("plan");
            target.put(field, 1000);
            assertThrows(NativeModelException.class, () -> NativeContext.restore(corrupt.toString(), "binding", options));
        }
        ObjectNode receipt = (ObjectNode) JSON.readTree(checkpoint.content());
        ((ObjectNode) receipt.path("harness").path("rejectedCalls").get(0)).put("argumentsSha256", "f".repeat(64));
        assertThrows(NativeModelException.class, () -> NativeContext.restore(receipt.toString(), "binding", options));
    }

    @Test void proactiveCompactionPreservesTaskCurrentPlanLatestExchangeAndExactByteEvidence() throws Exception {
        NativeOptions loose = options(262_144);
        NativeContext context = NativeContext.fresh("Original task: retain this exactly.", "binding", loose);
        var plan = plan("plan", 0, "IN_PROGRESS");
        complete(context, plan, context.harness.updatePlan(plan));
        complete(context, new NativeModel.ToolCall("old", "read_file", "{\"path\":\"old.txt\"}"),
                new NativeTools.ToolResult("Old observations 汉字 ".repeat(400), false, null, false));
        complete(context, new NativeModel.ToolCall("latest", "read_file", "{\"path\":\"latest.txt\"}"),
                new NativeTools.ToolResult("Latest observations 汉字 ".repeat(400), false, null, false));
        List<NativeModel.ToolDefinition> tools = List.of(NativeHarness.definition());
        int bytes = OpenAiChatModel.requestBytes(loose, context.messages(), tools, 256);
        NativeOptions tight = options((int) ((long) bytes * 100 / 95 + 1));
        assertTrue(bytes < tight.maxContextBytes(), "This is a proactive soft-pressure case, not a hard overflow");
        assertTrue(context.compact(tight, tools, 256));
        var budget = JSON.readTree(context.budgetJson(tight, tools, 256, bytes));
        assertEquals(bytes, budget.path("requestBytesBeforeCompaction").asInt());
        assertEquals(OpenAiChatModel.requestBytes(tight, context.messages(), tools, 256), budget.path("requestBytes").asInt());
        assertTrue(budget.path("requestBytes").asInt() <= tight.maxContextBytes());
        assertTrue(context.compactedTurns > 0);
        assertEquals("latest", context.history.getFirst().toolCalls().getFirst().id());
        assertEquals(1, context.harness.plan.revision());
        assertEquals("Original task: retain this exactly.", context.messages().get(1).content());
        assertEquals(3, context.modelTurns);
        assertEquals(3, context.completedTools);
        assertEquals(36, context.totalTokens);
        assertEquals(context.harness.plan, NativeContext.restore(context.checkpoint(1).content(), "binding", tight).harness.plan);
    }

    @Test void softTargetNeverRejectsAnIrreducibleRequestThatFitsTheHardByteBudget() {
        NativeOptions loose = options(262_144);
        NativeContext context = NativeContext.fresh("汉字 \"quoted\"\n".repeat(400), "binding", loose);
        List<NativeModel.ToolDefinition> tools = List.of(NativeHarness.definition());
        int bytes = OpenAiChatModel.requestBytes(loose, context.messages(), tools, 256);
        NativeOptions tight = options(bytes + 1);
        assertFalse(context.compact(tight, tools, 256));
        assertEquals(bytes, OpenAiChatModel.requestBytes(tight, context.messages(), tools, 256));
    }

    static NativeOptions options(int context) {
        return options(context, Map.of());
    }

    static NativeOptions options(int context, Map<String, List<String>> commands) {
        return new NativeOptions(true, URI.create("http://127.0.0.1:1/chat"), "fixture", "", true,
                Duration.ofSeconds(3), Duration.ofSeconds(30), 16, 64, 10000, 256,
                1_048_576, 1_048_576, 65_536, 16_384, Duration.ofSeconds(3), commands, context);
    }

    static NativeModel.ToolCall plan(String id, int revision, String status) {
        return new NativeModel.ToolCall(id, "update_plan", "{\"revision\":" + revision
                + ",\"steps\":[{\"id\":\"inspect\",\"title\":\"Inspect fixture\",\"status\":\"" + status + "\"}]}");
    }

    private static void complete(NativeContext context, NativeModel.ToolCall call, NativeTools.ToolResult result) {
        context.seenCallIds.add(call.id()); context.modelTurns++; context.totalTokens += 12;
        context.appendModelTurn(new NativeModel.Turn("", List.of(call), new NativeModel.Usage(10, 2, 12)));
        context.appendToolResult(call, result);
    }
}
