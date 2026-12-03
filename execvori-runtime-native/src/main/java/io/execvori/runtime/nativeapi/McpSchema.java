package io.execvori.runtime.nativeapi;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/** A deliberately bounded JSON Schema 2020-12 subset; unsupported keywords are refused, never ignored. */
public final class McpSchema {
    private static final Set<String> KEYS = Set.of("$schema", "title", "description", "default", "examples", "type",
            "enum", "const", "properties", "required", "additionalProperties", "items", "minItems", "maxItems",
            "minLength", "maxLength", "minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum");
    private static final Set<String> TYPES = Set.of("object", "array", "string", "integer", "number", "boolean", "null");
    private McpSchema() { }

    public static void validateSchema(JsonNode schema) {
        if (schema == null || !schema.isObject() || !"object".equals(schema.path("type").asText()))
            throw invalid("MCP tool schemas require an object root");
        checkSchema(schema, 0, new int[]{0});
    }

    public static void validateArguments(JsonNode schema, JsonNode arguments) {
        if (arguments == null || !arguments.isObject()) throw invalid("MCP arguments require a JSON object");
        validateValue(arguments, 0, new int[]{0});
        matches(schema, arguments, 0);
    }

    private static void checkSchema(JsonNode schema, int depth, int[] count) {
        if (depth > 12 || ++count[0] > 1024 || !schema.isObject())
            throw invalid("MCP schema exceeds the supported structural limits");
        schema.fieldNames().forEachRemaining(key -> {
            if (!KEYS.contains(key)) throw invalid("MCP schema contains an unsupported keyword");
        });
        if (schema.has("$schema") && (!schema.get("$schema").isTextual()
                || !Set.of("https://json-schema.org/draft/2020-12/schema", "https://json-schema.org/draft/2020-12/schema#")
                        .contains(schema.get("$schema").textValue())))
            throw invalid("Only the JSON Schema 2020-12 dialect is supported");
        if (schema.has("type") && (!schema.get("type").isTextual() || !TYPES.contains(schema.get("type").textValue())))
            throw invalid("MCP schema type must be one supported scalar type name");
        for (String key : Set.of("title", "description"))
            if (schema.has(key) && (!schema.get(key).isTextual() || schema.get(key).textValue().length() > 4096))
                throw invalid("MCP schema annotations must be bounded text");
        JsonNode properties = schema.get("properties");
        if (properties != null) {
            if (!properties.isObject() || properties.size() > 64) throw invalid("MCP properties require a bounded object");
            properties.fields().forEachRemaining(entry -> {
                if (entry.getKey().length() > 128 || entry.getKey().chars().anyMatch(Character::isISOControl))
                    throw invalid("MCP schema property names must be bounded printable text");
                checkSchema(entry.getValue(), depth + 1, count);
            });
        }
        JsonNode required = schema.get("required");
        if (required != null) {
            if (!required.isArray() || required.size() > 64) throw invalid("MCP required fields must be a bounded array");
            Set<String> names = new HashSet<>();
            for (JsonNode field : required) if (!field.isTextual() || field.textValue().length() > 128
                    || !names.add(field.textValue())) throw invalid("MCP required fields must be unique strings");
        }
        JsonNode additional = schema.get("additionalProperties");
        if (additional != null && !additional.isBoolean()) checkSchema(additional, depth + 1, count);
        JsonNode items = schema.get("items");
        if (items != null) checkSchema(items, depth + 1, count);
        for (String key : Set.of("minItems", "maxItems", "minLength", "maxLength")) {
            JsonNode bound = schema.get(key);
            if (bound != null && (!bound.isIntegralNumber() || !bound.canConvertToInt()
                    || bound.intValue() < 0 || bound.intValue() > 1_048_576)) throw invalid("Invalid MCP schema size bound");
        }
        for (String key : Set.of("minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum"))
            if (schema.has(key) && !schema.get(key).isNumber()) throw invalid("Invalid MCP schema numeric bound");
        JsonNode enumeration = schema.get("enum");
        if (enumeration != null) {
            if (!enumeration.isArray() || enumeration.isEmpty() || enumeration.size() > 64)
                throw invalid("MCP enum must be a bounded nonempty array");
            for (int i = 0; i < enumeration.size(); i++) for (int j = 0; j < i; j++)
                if (equivalent(enumeration.get(i), enumeration.get(j))) throw invalid("MCP enum values must be distinct");
        }
        validateValue(schema, 0, new int[]{0});
    }

    private static void matches(JsonNode schema, JsonNode value, int depth) {
        if (depth > 16) throw invalid("MCP arguments exceed the schema nesting limit");
        if (schema.has("type")) {
            boolean accepted = switch (schema.get("type").textValue()) {
                case "object" -> value.isObject();
                case "array" -> value.isArray();
                case "string" -> value.isTextual();
                case "integer" -> value.isNumber() && value.decimalValue().stripTrailingZeros().scale() <= 0;
                case "number" -> value.isNumber();
                case "boolean" -> value.isBoolean();
                case "null" -> value.isNull();
                default -> false;
            };
            if (!accepted) throw schemaMismatch("MCP arguments do not match the declared type");
        }
        if (schema.has("const") && !equivalent(schema.get("const"), value))
            throw schemaMismatch("MCP arguments do not match the declared constant");
        if (schema.has("enum")) {
            boolean found = false;
            for (JsonNode candidate : schema.get("enum")) if (equivalent(candidate, value)) { found = true; break; }
            if (!found) throw schemaMismatch("MCP arguments do not match the declared enum");
        }
        if (value.isObject()) {
            JsonNode required = schema.get("required");
            if (required != null) for (JsonNode name : required)
                if (!value.has(name.textValue())) throw schemaMismatch("MCP arguments omit a required property");
            JsonNode properties = schema.path("properties"), additional = schema.get("additionalProperties");
            Iterator<Map.Entry<String, JsonNode>> fields = value.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                if (properties.has(field.getKey())) matches(properties.get(field.getKey()), field.getValue(), depth + 1);
                else if (additional != null) {
                    if (additional.isBoolean()) { if (!additional.booleanValue()) throw schemaMismatch("MCP arguments contain an undeclared property"); }
                    else matches(additional, field.getValue(), depth + 1);
                }
            }
        }
        if (value.isArray()) {
            size(schema, "minItems", "maxItems", value.size());
            if (schema.has("items")) for (JsonNode item : value) matches(schema.get("items"), item, depth + 1);
        }
        if (value.isTextual()) size(schema, "minLength", "maxLength",
                value.textValue().codePointCount(0, value.textValue().length()));
        if (value.isNumber()) {
            BigDecimal number = value.decimalValue();
            if (schema.has("minimum") && number.compareTo(schema.get("minimum").decimalValue()) < 0
                    || schema.has("maximum") && number.compareTo(schema.get("maximum").decimalValue()) > 0
                    || schema.has("exclusiveMinimum") && number.compareTo(schema.get("exclusiveMinimum").decimalValue()) <= 0
                    || schema.has("exclusiveMaximum") && number.compareTo(schema.get("exclusiveMaximum").decimalValue()) >= 0)
                throw schemaMismatch("MCP arguments exceed the declared numeric bounds");
        }
    }

    private static void size(JsonNode schema, String min, String max, int length) {
        if (schema.has(min) && length < schema.get(min).intValue() || schema.has(max) && length > schema.get(max).intValue())
            throw schemaMismatch("MCP arguments exceed the declared size bounds");
    }

    static void validateValue(JsonNode value, int depth, int[] count) {
        if (value == null || depth > 32 || ++count[0] > 16_384) throw invalid("MCP JSON exceeds the structural budget");
        if (value.isTextual()) validUnicode(value.textValue());
        if (value.isObject()) value.fields().forEachRemaining(entry -> {
            validUnicode(entry.getKey()); validateValue(entry.getValue(), depth + 1, count);
        });
        else if (value.isArray()) for (JsonNode child : value) validateValue(child, depth + 1, count);
    }

    static void validUnicode(String value) {
        for (int i = 0; i < value.length(); i++) {
            char current = value.charAt(i);
            if (Character.isHighSurrogate(current)) {
                if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i))) throw invalid("MCP JSON contains invalid Unicode");
            } else if (Character.isLowSurrogate(current)) throw invalid("MCP JSON contains invalid Unicode");
        }
    }

    private static boolean equivalent(JsonNode left, JsonNode right) {
        if (left.isNumber() && right.isNumber()) return left.decimalValue().compareTo(right.decimalValue()) == 0;
        if (left.isArray() && right.isArray()) {
            if (left.size() != right.size()) return false;
            for (int i = 0; i < left.size(); i++) if (!equivalent(left.get(i), right.get(i))) return false;
            return true;
        }
        if (left.isObject() && right.isObject()) {
            if (left.size() != right.size()) return false;
            Iterator<Map.Entry<String, JsonNode>> fields = left.fields();
            while (fields.hasNext()) { var field = fields.next(); if (!right.has(field.getKey()) || !equivalent(field.getValue(), right.get(field.getKey()))) return false; }
            return true;
        }
        return left.equals(right);
    }

    private static NativeTools.ToolException invalid(String message) { return new NativeTools.ToolException(message); }
    private static NativeTools.ToolException schemaMismatch(String message) { return new NativeTools.ArgumentSchemaException(message); }
}
