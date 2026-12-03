package io.execvori.runtime.nativeapi;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/** Checkpoint-owned planning and bounded feedback. None of this state grants tool authority. */
final class NativeHarness {
    static final int MAX_CORRECTIONS = 3;
    static final String PROVENANCE = "native-harness";
    static final String PREFLIGHT_REFUSAL = "The entire proposed tool batch was refused before execution. No tool in this batch ran. ";
    private static final Set<String> STATUSES = Set.of("PENDING", "IN_PROGRESS", "COMPLETED", "BLOCKED");
    private static final Set<String> KINDS = Set.of("NONE", "PREFLIGHT_REJECTED", "TOOL_FAILURE", "DENIED",
            "REPEATED_FAILURE", "DENIED_REPLAY", "EXHAUSTED");
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32)
                    .maxStringLength(131_072).maxNumberLength(32).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    record Step(String id, String title, String status) { }
    record Plan(int revision, List<Step> steps) { }
    record RejectedCall(String id, String name, String argumentsSha256) { }
    record Image(Plan plan, int attempts, List<String> failedFingerprints, List<String> deniedFingerprints,
                 List<RejectedCall> rejectedCalls, boolean correctionPending, boolean stopped,
                 String lastKind, String lastToolId, String lastToolName, String reason) { }

    Plan plan;
    int attempts;
    final Set<String> failedFingerprints;
    final Set<String> deniedFingerprints;
    final List<RejectedCall> rejectedCalls;
    boolean correctionPending;
    boolean stopped;
    String lastKind;
    String lastToolId;
    String lastToolName;
    String reason;

    NativeHarness(Image image) {
        plan = image.plan(); attempts = image.attempts();
        failedFingerprints = new java.util.LinkedHashSet<>(image.failedFingerprints());
        deniedFingerprints = new java.util.LinkedHashSet<>(image.deniedFingerprints());
        rejectedCalls = new ArrayList<>(image.rejectedCalls());
        correctionPending = image.correctionPending(); stopped = image.stopped();
        lastKind = image.lastKind(); lastToolId = image.lastToolId(); lastToolName = image.lastToolName(); reason = image.reason();
    }

    static Image empty() {
        return new Image(new Plan(0, List.of()), 0, List.of(), List.of(), List.of(), false, false, "NONE", "", "", "");
    }

    Image image() {
        return new Image(plan, attempts, List.copyOf(failedFingerprints), List.copyOf(deniedFingerprints),
                List.copyOf(rejectedCalls), correctionPending, stopped, lastKind, lastToolId, lastToolName, reason);
    }

    static NativeModel.ToolDefinition definition() {
        ObjectNode schema = JSON.createObjectNode().put("type", "object").put("additionalProperties", false);
        schema.putArray("required").add("revision").add("steps");
        ObjectNode properties = schema.putObject("properties");
        properties.putObject("revision").put("type", "integer").put("minimum", 0);
        ObjectNode steps = properties.putObject("steps").put("type", "array").put("minItems", 1).put("maxItems", 32);
        ObjectNode item = steps.putObject("items").put("type", "object").put("additionalProperties", false);
        item.putArray("required").add("id").add("title").add("status");
        ObjectNode fields = item.putObject("properties");
        fields.putObject("id").put("type", "string").put("pattern", "^[A-Za-z0-9_-]{1,64}$");
        fields.putObject("title").put("type", "string").put("minLength", 1).put("maxLength", 256);
        fields.putObject("status").put("type", "string").putArray("enum")
                .add("PENDING").add("IN_PROGRESS").add("COMPLETED").add("BLOCKED");
        return new NativeModel.ToolDefinition("update_plan", "Replace the model-reported task plan at its current revision (initially 0). "
                + "At most one step may be IN_PROGRESS. This records progress only; it grants no permission and is not independent verification.", schema);
    }

    static Plan proposal(NativeModel.ToolCall call) {
        try {
            if (call.arguments().getBytes(StandardCharsets.UTF_8).length > 32_768)
                throw new NativeTools.ToolException("Task plan arguments exceed their byte limit");
            JsonNode root = JSON.readTree(call.arguments());
            if (root == null || !root.isObject() || root.size() != 2 || !root.path("revision").isIntegralNumber()
                    || !root.path("revision").canConvertToInt() || root.path("revision").intValue() < 0
                    || !root.path("steps").isArray()) throw refusal("update_plan requires only an integer revision and a steps array");
            List<Step> steps = new ArrayList<>();
            for (JsonNode step : root.path("steps")) {
                if (!step.isObject() || step.size() != 3 || !step.path("id").isTextual()
                        || !step.path("title").isTextual() || !step.path("status").isTextual())
                    throw refusal("Each task-plan step requires only text id, title and status fields");
                steps.add(new Step(step.path("id").textValue(), step.path("title").textValue(), step.path("status").textValue()));
            }
            Plan proposed = new Plan(root.path("revision").intValue(), List.copyOf(steps));
            validatePlan(proposed, false);
            return proposed;
        } catch (java.io.IOException invalid) { throw new NativeTools.ToolException("Task plan arguments must be valid JSON"); }
    }

    /** Damaged wire JSON is not a safe schema-value correction opportunity. */
    static boolean hasCompleteArguments(NativeModel.ToolCall call) {
        try {
            JsonNode arguments = JSON.readTree(call.arguments());
            return arguments != null && arguments.isObject();
        } catch (java.io.IOException invalid) { return false; }
    }

    NativeTools.ToolResult updatePlan(NativeModel.ToolCall call) {
        Plan proposed = proposal(call);
        if (proposed.revision() != plan.revision())
            return new NativeTools.ToolResult("Task plan revision conflict; the current revision is " + plan.revision()
                    + ". No plan changed. Review the current plan and submit a new call with that revision.", true, null, false);
        plan = new Plan(plan.revision() + 1, proposed.steps());
        return new NativeTools.ToolResult(planJson(), false, null, false);
    }

    String planJson() {
        ObjectNode value = JSON.createObjectNode().put("version", 1).put("revision", plan.revision()).put("modelReported", true);
        value.set("steps", JSON.valueToTree(plan.steps()));
        return value.toString();
    }

    String correctionJson() {
        return JSON.createObjectNode().put("version", 1).put("attempts", attempts).put("maxAttempts", MAX_CORRECTIONS)
                .put("remaining", MAX_CORRECTIONS - attempts).put("lastKind", lastKind).put("lastToolId", lastToolId)
                .put("lastToolName", lastToolName).put("stopped", stopped).put("reason", reason).toString();
    }

    void nextModelTurn() { correctionPending = false; }

    boolean deniedReplay(NativeModel.ToolCall call) {
        if (!deniedFingerprints.contains(requestFingerprint(call))) return false;
        stop("DENIED_REPLAY", call, "A previously denied tool request was proposed again; no tool or new approval was issued.");
        return true;
    }

    void denied(NativeModel.ToolCall call) {
        deniedFingerprints.add(requestFingerprint(call));
        last("DENIED", call, "The permission decision was denied. This exact request cannot be replayed in this checkpoint lineage.");
    }

    void rejected(List<NativeModel.ToolCall> calls) {
        for (NativeModel.ToolCall call : calls)
            rejectedCalls.add(new RejectedCall(call.id(), call.name(), hash(call.arguments())));
    }

    boolean isRejected(NativeModel.ToolCall call) {
        return rejectedCalls.stream().anyMatch(receipt -> receipt.id().equals(call.id()) && receipt.name().equals(call.name())
                && receipt.argumentsSha256().equals(hash(call.arguments())));
    }

    void failed(String kind, NativeModel.ToolCall call, String result) {
        if (stopped) return;
        String fingerprint = hash(requestFingerprint(call) + "\n" + result);
        if (!failedFingerprints.add(fingerprint)) {
            stop("REPEATED_FAILURE", call, "The same request produced the same confirmed failure again; automatic correction stopped.");
        } else if (!correctionPending && attempts >= MAX_CORRECTIONS) {
            stop("EXHAUSTED", call, "The three correction opportunities for this checkpoint lineage are exhausted.");
        } else {
            if (!correctionPending) attempts++;
            correctionPending = true;
            last(kind, call, "Confirmed feedback is available for a new corrected request; existing permissions and all run budgets still apply.");
        }
    }

    void stop(String kind, NativeModel.ToolCall call, String message) {
        stopped = true; correctionPending = false; last(kind, call, message);
    }

    private void last(String kind, NativeModel.ToolCall call, String message) {
        lastKind = kind; lastToolId = call.id(); lastToolName = call.name(); reason = message;
    }

    static void validate(Image image, Set<String> seen, int completedTools, int maximumTools) {
        if (image == null || image.plan() == null || image.attempts() < 0 || image.attempts() > MAX_CORRECTIONS
                || image.failedFingerprints() == null || image.deniedFingerprints() == null || image.rejectedCalls() == null
                || image.lastKind() == null || !KINDS.contains(image.lastKind()) || image.lastToolId() == null
                || image.lastToolName() == null || image.reason() == null || image.reason().length() > 512
                || (image.stopped() && image.correctionPending())
                || (image.correctionPending() && image.attempts() == 0)
                || image.plan().revision() > completedTools || image.rejectedCalls().size() > completedTools)
            throw refusal("Native harness checkpoint state is invalid");
        validatePlan(image.plan(), true);
        for (List<String> values : List.of(image.failedFingerprints(), image.deniedFingerprints())) {
            Set<String> unique = new HashSet<>();
            if (values.size() > maximumTools) throw refusal("Native harness checkpoint exceeds its feedback bound");
            for (String value : values)
                if (value == null || !value.matches("[a-f0-9]{64}") || !unique.add(value))
                    throw refusal("Native harness checkpoint fingerprints are invalid");
        }
        if (image.attempts() > image.failedFingerprints().size()) throw refusal("Native correction accounting is invalid");
        if (image.lastKind().equals("NONE")) {
            if (!image.lastToolId().isEmpty() || !image.lastToolName().isEmpty() || !image.reason().isEmpty()
                    || image.attempts() != 0 || !image.deniedFingerprints().isEmpty() || image.stopped())
                throw refusal("Native initial correction state is invalid");
        } else if (!seen.contains(image.lastToolId()) || !image.lastToolName().matches("[A-Za-z0-9_-]{1,64}"))
            throw refusal("Native correction identity is invalid");
        Set<String> rejected = new HashSet<>();
        for (RejectedCall receipt : image.rejectedCalls())
            if (receipt == null || !seen.contains(receipt.id()) || !rejected.add(receipt.id()) || receipt.name() == null
                    || !receipt.name().matches("[A-Za-z0-9_-]{1,64}") || receipt.argumentsSha256() == null
                    || !receipt.argumentsSha256().matches("[a-f0-9]{64}"))
                throw refusal("Native preflight refusal receipt is invalid");
    }

    private static void validatePlan(Plan plan, boolean allowEmpty) {
        if (plan.revision() < 0 || plan.steps() == null || plan.steps().size() > 32
                || (plan.steps().isEmpty() && (!allowEmpty || plan.revision() != 0))
                || (!plan.steps().isEmpty() && allowEmpty && plan.revision() == 0))
            throw refusal("Task plan requires one to 32 steps and a valid revision");
        Set<String> ids = new HashSet<>();
        int active = 0;
        for (Step step : plan.steps()) {
            if (step == null || step.id() == null || !step.id().matches("[A-Za-z0-9_-]{1,64}") || !ids.add(step.id())
                    || step.title() == null || step.title().isBlank() || step.title().length() > 256
                    || step.title().chars().anyMatch(Character::isISOControl) || step.status() == null || !STATUSES.contains(step.status()))
                throw refusal("Task plan steps require unique ids, bounded printable titles and supported statuses");
            if (step.status().equals("IN_PROGRESS")) active++;
        }
        if (active > 1) throw refusal("Only one task-plan step may be in progress");
    }

    private static String requestFingerprint(NativeModel.ToolCall call) {
        try { return hash(call.name() + "\n" + canonical(JSON.readTree(call.arguments()))); }
        catch (java.io.IOException invalid) { return hash(call.name() + "\n" + call.arguments()); }
    }

    private static JsonNode canonical(JsonNode value) {
        if (value == null) return JSON.nullNode();
        if (value.isObject()) {
            ObjectNode sorted = JSON.createObjectNode();
            java.util.TreeSet<String> names = new java.util.TreeSet<>(); value.fieldNames().forEachRemaining(names::add);
            names.forEach(name -> sorted.set(name, canonical(value.get(name)))); return sorted;
        }
        if (value.isArray()) {
            var array = JSON.createArrayNode(); value.forEach(item -> array.add(canonical(item))); return array;
        }
        return value;
    }

    static String hash(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static NativeTools.ToolException refusal(String message) { return new NativeTools.ArgumentSchemaException(message); }
}
