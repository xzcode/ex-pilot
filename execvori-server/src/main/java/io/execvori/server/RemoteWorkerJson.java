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
import java.util.Set;
import java.util.UUID;

/** Explicit request schemas; neither transport accepts executable class names or implicit coercions. */
final class RemoteWorkerJson {
    static final ObjectMapper MAPPER = createMapper();

    static ObjectMapper createMapper() {
        return new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(24)
                    .maxStringLength(1_048_576).maxNumberLength(24).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            // The JDK listener can initialize this class before any local Spring request.
            // Its platform context class loader cannot discover modules inside an executable JAR.
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    }

    private RemoteWorkerJson() {}

    static JsonNode read(byte[] bytes) throws IOException {
        return MAPPER.readTree(bytes);
    }

    static void object(JsonNode body, Set<String> fields) {
        if (body == null || !body.isObject()) throw new IllegalArgumentException("A JSON object is required");
        body.fieldNames().forEachRemaining(field -> {
            if (!fields.contains(field)) throw new IllegalArgumentException("The request contains an unknown field");
        });
    }

    static String text(JsonNode body, String field, int max) {
        JsonNode value = body.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()
                || value.textValue().length() > max) {
            throw new IllegalArgumentException(field + " requires bounded nonblank text");
        }
        return value.textValue();
    }

    static long number(JsonNode body, String field, long min, long max) {
        JsonNode value = body.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()
                || value.longValue() < min || value.longValue() > max) {
            throw new IllegalArgumentException(field + " requires an integer in the allowed range");
        }
        return value.longValue();
    }

    static boolean flag(JsonNode body, String field) {
        JsonNode value = body.get(field);
        if (value == null || !value.isBoolean()) {
            throw new IllegalArgumentException(field + " requires a boolean");
        }
        return value.booleanValue();
    }

    static UUID uuid(JsonNode body, String field) {
        String value = text(body, field, 36);
        try {
            UUID parsed = UUID.fromString(value);
            if (!parsed.toString().equalsIgnoreCase(value)) throw new IllegalArgumentException();
            return parsed;
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException(field + " requires a canonical UUID");
        }
    }

    static void page(int limit, long offset) {
        if (limit < 1 || limit > 1000 || offset < 0) {
            throw new IllegalArgumentException("limit must be between 1 and 1000; offset must be nonnegative");
        }
    }
}
