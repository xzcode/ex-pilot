package io.execvori.server;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Strict human-access input; timestamps also work before the first Spring request in a packaged JAR. */
final class RemoteAccessJson {
    static final int BODY_LIMIT = 16_384;
    static final int TASK_BODY_LIMIT = 65_536;
    static final ObjectMapper MAPPER = new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(12)
                    .maxStringLength(BODY_LIMIT).maxNumberLength(24).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .registerModule(new JavaTimeModule()).disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    private RemoteAccessJson() { }

    static JsonNode read(byte[] bytes) {
        return read(bytes, BODY_LIMIT);
    }

    static JsonNode read(byte[] bytes, int maximumBytes) {
        if (maximumBytes != BODY_LIMIT && maximumBytes != TASK_BODY_LIMIT)
            throw new IllegalArgumentException("Unsupported body bound");
        if (bytes == null || bytes.length == 0 || bytes.length > maximumBytes) {
            throw new IllegalArgumentException("A bounded JSON request body is required");
        }
        try { return MAPPER.readTree(bytes); }
        catch (IOException invalid) { throw new IllegalArgumentException("A valid JSON request body is required"); }
    }

    static void object(JsonNode body, Set<String> fields) { RemoteWorkerJson.object(body, fields); }
    static boolean flag(JsonNode body, String field) { return RemoteWorkerJson.flag(body, field); }
    static long number(JsonNode body, String field, long minimum, long maximum) {
        return RemoteWorkerJson.number(body, field, minimum, maximum);
    }
    static String text(JsonNode body, String field, int maximum) {
        String value = RemoteWorkerJson.text(body, field, maximum);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i == value.length() || !Character.isLowSurrogate(value.charAt(i))) {
                    throw new IllegalArgumentException("Text must contain valid Unicode");
                }
            } else if (Character.isLowSurrogate(c)) throw new IllegalArgumentException("Text must contain valid Unicode");
        }
        return value;
    }
    static UUID uuid(String value) {
        try {
            UUID id = UUID.fromString(value);
            if (!id.toString().equals(value)) throw new IllegalArgumentException();
            return id;
        } catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("A canonical UUID is required"); }
    }
    static List<UUID> projects(JsonNode body) {
        JsonNode values = body.get("projectIds");
        if (values == null || !values.isArray() || values.isEmpty() || values.size() > 100) {
            throw new IllegalArgumentException("Select between 1 and 100 explicit project IDs");
        }
        var result = new ArrayList<UUID>();
        for (JsonNode value : values) {
            if (!value.isTextual()) throw new IllegalArgumentException("Project IDs must be UUID strings");
            result.add(uuid(value.textValue()));
        }
        return List.copyOf(result);
    }
}
