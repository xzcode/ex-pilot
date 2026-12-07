package io.execvori.server;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import static io.execvori.server.WorkbenchConfiguration.*;

/** Same-origin local-operator settings; never exposed by the remote supervision listener. */
@RestController
@RequestMapping(value = "/api/v1/workbench", produces = MediaType.APPLICATION_JSON_VALUE)
class WorkbenchConfigurationController {
    private final WorkbenchService workbench;

    WorkbenchConfigurationController(WorkbenchService workbench) { this.workbench = workbench; }

    @GetMapping
    Mono<Snapshot> snapshot() { return blocking(workbench::snapshot); }

    @PostMapping(value = "/providers", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Snapshot> provider(@RequestBody JsonNode body) {
        object(body, Set.of("expectedRevision", "id", "name", "kind", "enabled", "endpoint", "apiKeyEnvironment",
                "apiKey", "clearApiKey", "allowLoopbackHttp", "executable", "arguments", "startupTimeoutSeconds", "runTimeoutSeconds"));
        String kind = text(body, "kind", null, 32);
        boolean nativeApi = kind.equals("native-api");
        String executable = nativeApi ? "" : kind.equals("claude-code") ? "claude" : kind;
        ProviderInput input = new ProviderInput(revision(body), optionalUuid(body, "id"), text(body, "name", null, 120), kind,
                bool(body, "enabled", false), text(body, "endpoint", nativeApi ? "https://api.openai.com/v1/chat/completions" : "", 2048),
                text(body, "apiKeyEnvironment", nativeApi ? "EX_NATIVE_API_KEY" : "", 128), text(body, "apiKey", null, 8192, true),
                bool(body, "clearApiKey", false), bool(body, "allowLoopbackHttp", false), text(body, "executable", executable, 4096),
                arguments(body), integer(body, "startupTimeoutSeconds", 30), integer(body, "runTimeoutSeconds", 300));
        return blocking(() -> workbench.saveProvider(input));
    }

    @PostMapping(value = "/quick-agent", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Snapshot> quickAgent(@RequestBody JsonNode body) {
        object(body, Set.of("expectedRevision", "preset", "model", "apiKey", "endpoint", "name", "executable"));
        long revision = revision(body);
        String preset = text(body, "preset", null, 32);
        String model = text(body, "model", "", 256);
        String key = text(body, "apiKey", null, 8192, true);
        String endpoint = text(body, "endpoint", "", 2048);
        String name = text(body, "name", "", 120);
        String executable = text(body, "executable", "", 4096);
        return blocking(() -> workbench.quickAgent(revision, preset, model, key, endpoint, name, executable));
    }

    @PostMapping(value = "/providers/{id}/delete", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Snapshot> deleteProvider(@PathVariable UUID id, @RequestBody JsonNode body) {
        object(body, Set.of("expectedRevision"));
        long revision = revision(body);
        return blocking(() -> workbench.deleteProvider(id, revision));
    }

    @PostMapping(value = "/providers/{id}/probe", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Probe> probe(@PathVariable UUID id, @RequestBody JsonNode body) {
        object(body, Set.of());
        return blocking(() -> workbench.probe(id));
    }

    @PostMapping(value = "/models", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Snapshot> model(@RequestBody JsonNode body) {
        object(body, Set.of("expectedRevision", "id", "providerId", "name", "model", "maxTurns", "maxToolCalls", "maxReportedTokens",
                "maxCompletionTokens", "requestTimeoutSeconds", "inputPricePerMillion", "outputPricePerMillion", "currency"));
        ModelInput input = new ModelInput(revision(body), optionalUuid(body, "id"), uuid(body, "providerId"),
                text(body, "name", null, 120), text(body, "model", "", 256), integer(body, "maxTurns", 8),
                integer(body, "maxToolCalls", 24), number(body, "maxReportedTokens", 100000),
                integer(body, "maxCompletionTokens", 4096), integer(body, "requestTimeoutSeconds", 30),
                decimal(body, "inputPricePerMillion"), decimal(body, "outputPricePerMillion"), text(body, "currency", "USD", 3));
        return blocking(() -> workbench.saveModel(input));
    }

    @PostMapping(value = "/models/{id}/delete", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Snapshot> deleteModel(@PathVariable UUID id, @RequestBody JsonNode body) {
        object(body, Set.of("expectedRevision"));
        long revision = revision(body);
        return blocking(() -> workbench.deleteModel(id, revision));
    }

    @PostMapping(value = "/templates", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Snapshot> template(@RequestBody JsonNode body) {
        object(body, Set.of("expectedRevision", "id", "name", "modelId", "instructions", "approvalPolicy"));
        TemplateInput input = new TemplateInput(revision(body), optionalUuid(body, "id"), text(body, "name", null, 120),
                uuid(body, "modelId"), text(body, "instructions", "", 8192), text(body, "approvalPolicy", "ASK", 16));
        return blocking(() -> workbench.saveTemplate(input));
    }

    @PostMapping(value = "/templates/{id}/delete", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Snapshot> deleteTemplate(@PathVariable UUID id, @RequestBody JsonNode body) {
        object(body, Set.of("expectedRevision"));
        long revision = revision(body);
        return blocking(() -> workbench.deleteTemplate(id, revision));
    }

    private static void object(JsonNode body, Set<String> fields) {
        if (body == null || !body.isObject()) throw new IllegalArgumentException("A JSON object is required");
        body.fieldNames().forEachRemaining(field -> {
            if (!fields.contains(field)) throw new IllegalArgumentException("Unknown workbench field: " + field);
        });
    }

    private static String text(JsonNode body, String key, String fallback, int maximum) {
        return text(body, key, fallback, maximum, false);
    }
    private static String text(JsonNode body, String key, String fallback, int maximum, boolean nullable) {
        JsonNode value = body.get(key);
        if (value == null || value.isNull()) {
            if (fallback != null || nullable) return fallback;
            throw new IllegalArgumentException(key + " is required");
        }
        if (!value.isTextual() || value.textValue().length() > maximum) throw new IllegalArgumentException(key + " must be bounded text");
        return value.textValue();
    }
    private static UUID optionalUuid(JsonNode body, String key) {
        if (!body.hasNonNull(key)) return null;
        return uuid(body, key);
    }
    private static UUID uuid(JsonNode body, String key) {
        String value = text(body, key, null, 36);
        try {
            UUID result = UUID.fromString(value);
            if (!result.toString().equals(value)) throw new IllegalArgumentException();
            return result;
        } catch (IllegalArgumentException invalid) { throw new IllegalArgumentException(key + " must be a canonical UUID"); }
    }
    private static boolean bool(JsonNode body, String key, boolean fallback) {
        if (!body.has(key)) return fallback;
        if (!body.get(key).isBoolean()) throw new IllegalArgumentException(key + " must be boolean");
        return body.get(key).booleanValue();
    }
    private static long number(JsonNode body, String key, long fallback) {
        if (!body.has(key)) return fallback;
        JsonNode value = body.get(key);
        if (!value.isIntegralNumber() || !value.canConvertToLong()) throw new IllegalArgumentException(key + " must be an integer");
        return value.longValue();
    }
    private static int integer(JsonNode body, String key, int fallback) {
        long value = number(body, key, fallback);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) throw new IllegalArgumentException(key + " is outside the supported integer range");
        return (int) value;
    }
    private static long revision(JsonNode body) {
        if (!body.has("expectedRevision")) throw new IllegalArgumentException("expectedRevision is required");
        long value = number(body, "expectedRevision", -1);
        if (value < 0) throw new IllegalArgumentException("expectedRevision must be nonnegative");
        return value;
    }
    private static BigDecimal decimal(JsonNode body, String key) {
        if (!body.hasNonNull(key)) return null;
        JsonNode value = body.get(key);
        if (!value.isNumber()) throw new IllegalArgumentException(key + " must be a number or null");
        return value.decimalValue();
    }
    private static List<String> arguments(JsonNode body) {
        JsonNode values = body.get("arguments");
        if (values == null) return List.of();
        if (!values.isArray() || values.size() > 32) throw new IllegalArgumentException("arguments must contain at most 32 strings");
        List<String> result = new ArrayList<>();
        for (JsonNode value : values) {
            if (!value.isTextual() || value.textValue().length() > 8192) throw new IllegalArgumentException("CLI arguments must be bounded strings");
            result.add(value.textValue());
        }
        return List.copyOf(result);
    }
    private static <T> Mono<T> blocking(Callable<T> operation) {
        return Mono.fromCallable(operation).subscribeOn(Schedulers.boundedElastic());
    }
}
