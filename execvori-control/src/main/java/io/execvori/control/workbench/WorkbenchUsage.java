package io.execvori.control.workbench;

import io.execvori.control.store.RunFollowUp;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.RuntimeEvent;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Reported increments and immutable operator prices; unknown coverage is never represented as a bill. */
public final class WorkbenchUsage {
    private WorkbenchUsage() { }

    public record RunUsage(UUID runId, UUID sessionId, String runtimeId, String model, String state,
                           long promptTokens, long completionTokens, long totalTokens, long reportedTurns,
                           Long modelCalls, Long unreportedCalls, String usageCoverage, Long elapsedMillis,
                           Long averageModelLatencyMillis, String inputPricePerMillion, String outputPricePerMillion,
                           String currency, String estimatedCost, String estimateCoverage,
                           UUID sourceRunId, String contextSha256, String userPrompt) { }

    public record SessionUsage(UUID sessionId, String runtimeId, long runCount, long promptTokens,
                               long completionTokens, long totalTokens, long reportedTurns, Long modelCalls,
                               Long unreportedCalls, String usageCoverage, Long elapsedMillis,
                               String estimatedCost, String currency, String estimateCoverage) { }

    public static RunUsage run(ManagedRun run, Session session, ProfileRuntime.Binding binding,
                               List<RuntimeEvent> events, RunFollowUp followUp, Instant asOf) {
        long prompt = 0, completion = 0, total = 0, reported = 0, latency = 0, timedCalls = 0;
        Instant started = null;
        boolean terminalEvidence = false;
        Map<String, Instant> calls = new HashMap<>();
        Set<String> completed = new HashSet<>();
        Set<UUID> seen = new HashSet<>();
        String model = binding == null ? "" : binding.model();
        for (RuntimeEvent event : events) {
            if (!seen.add(event.eventId())) continue;
            if (event.payload() instanceof EventPayload.RunFinished) terminalEvidence = true;
            if (event.payload() instanceof EventPayload.StateChanged state && state.current() == RunState.RUNNING && started == null)
                started = event.timestamp();
            if (event.payload() instanceof EventPayload.RuntimeStarted runtime && model.isBlank() && runtime.model() != null)
                model = runtime.model();
            if (event.payload() instanceof EventPayload.ModelUsage usage) {
                prompt = Math.addExact(prompt, usage.promptTokens()); completion = Math.addExact(completion, usage.completionTokens());
                total = Math.addExact(total, usage.totalTokens()); reported++;
            }
            if (event.payload() instanceof EventPayload.ToolUpdated tool && tool.tool().equals("model")) {
                if (tool.status().equals("started")) calls.putIfAbsent(tool.itemId(), event.timestamp());
                else if (tool.status().equals("completed") && calls.containsKey(tool.itemId()) && completed.add(tool.itemId())) {
                    latency = Math.addExact(latency, Math.max(0, Duration.between(calls.get(tool.itemId()), event.timestamp()).toMillis()));
                    timedCalls++;
                }
            }
        }
        boolean knownCalls = binding != null && binding.baseRuntimeId().equals("native-api")
                || session.runtimeId().equals("native-api") || !calls.isEmpty();
        Long modelCalls = knownCalls ? (long) calls.size() : null;
        Long unreported = modelCalls == null ? null : Math.max(0L, modelCalls - reported);
        String coverage = reported == 0 ? "unknown" : modelCalls != null && reported == modelCalls && terminalEvidence
                ? "complete" : "partial";
        Long elapsed = started == null ? null : Math.max(0, Duration.between(started,
                run.run().state().isTerminal() ? run.run().updatedAt() : asOf).toMillis());
        String inputPrice = binding == null || binding.inputPricePerMillion() == null ? null : decimal(binding.inputPricePerMillion());
        String outputPrice = binding == null || binding.outputPricePerMillion() == null ? null : decimal(binding.outputPricePerMillion());
        String currency = binding == null ? null : binding.currency();
        String cost = inputPrice == null || reported == 0 ? null : decimal(binding.inputPricePerMillion().multiply(BigDecimal.valueOf(prompt))
                .add(binding.outputPricePerMillion().multiply(BigDecimal.valueOf(completion)))
                .divide(BigDecimal.valueOf(1_000_000), 8, RoundingMode.HALF_UP));
        String estimate = inputPrice == null ? "unpriced" : reported == 0 ? "unknown" : coverage;
        return new RunUsage(run.run().id(), session.id(), session.runtimeId(), model, run.run().state().name(),
                prompt, completion, total, reported, modelCalls, unreported, coverage, elapsed,
                timedCalls == 0 ? null : latency / timedCalls, inputPrice, outputPrice, currency, cost, estimate,
                followUp == null ? null : followUp.sourceRunId(), followUp == null ? null : followUp.contextSha256(),
                followUp == null ? null : followUp.userPrompt());
    }

    public static SessionUsage session(Session session, List<RunUsage> rows) {
        long prompt = 0, completion = 0, total = 0, reported = 0, calls = 0, missing = 0, elapsed = 0;
        boolean knownCalls = true, knownElapsed = false, complete = !rows.isEmpty(), priced = !rows.isEmpty();
        boolean anyCost = false;
        String currency = null;
        BigDecimal cost = BigDecimal.ZERO;
        for (RunUsage row : rows) {
            prompt = Math.addExact(prompt, row.promptTokens()); completion = Math.addExact(completion, row.completionTokens());
            total = Math.addExact(total, row.totalTokens()); reported = Math.addExact(reported, row.reportedTurns());
            if (row.modelCalls() == null) knownCalls = false; else calls = Math.addExact(calls, row.modelCalls());
            if (row.unreportedCalls() != null) missing = Math.addExact(missing, row.unreportedCalls());
            complete &= row.usageCoverage().equals("complete");
            if (row.elapsedMillis() != null) { elapsed = Math.addExact(elapsed, row.elapsedMillis()); knownElapsed = true; }
            priced &= !row.estimateCoverage().equals("unpriced");
            if (row.currency() != null) {
                if (currency != null && !currency.equals(row.currency())) throw new IllegalStateException("A session has inconsistent frozen currencies");
                currency = row.currency();
            }
            if (row.estimatedCost() != null) { cost = cost.add(new BigDecimal(row.estimatedCost())); anyCost = true; }
        }
        String coverage = reported == 0 ? "unknown" : complete ? "complete" : "partial";
        return new SessionUsage(session.id(), session.runtimeId(), rows.size(), prompt, completion, total, reported,
                knownCalls ? calls : null, knownCalls ? missing : null, coverage, knownElapsed ? elapsed : null,
                anyCost ? decimal(cost) : null, currency, !priced ? "unpriced" : !anyCost ? "unknown" : coverage);
    }

    private static String decimal(BigDecimal value) { return value.stripTrailingZeros().toPlainString(); }
}
