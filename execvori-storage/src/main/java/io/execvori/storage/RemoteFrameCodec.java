package io.execvori.storage;

import static io.execvori.control.remote.RemoteProtocol.*;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RuntimeApproval;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

/** A strict bounded wire codec with an explicit payload allowlist and deterministic canonical JSON. */
public final class RemoteFrameCodec {
    public static final int MAX_FRAME_BYTES = 1_000_000;
    private static final Set<String> FIELDS = Set.of("sequence", "kind", "eventType", "payload", "approval", "result", "summary", "cleanupConfirmed");
    private final ObjectMapper mapper = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(20).maxStringLength(MAX_FRAME_BYTES).build()).build())
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS);
    public RemoteFrameCodec() { }
    public String encode(Frame frame) {
        try {
            ObjectNode root = mapper.createObjectNode(); root.put("sequence", frame.sequence()); root.put("kind", frame.kind().name());
            root.put("eventType", frame.eventType() == null ? null : frame.eventType().name());
            root.set("payload", mapper.valueToTree(frame.payload()));
            if (frame.approval() == null) root.putNull("approval");
            else {
                // The Worker protocol retains its original three fields. Typed local-read context
                // is trusted only inside a local adapter and must never cross this wire boundary.
                ObjectNode approval = root.putObject("approval");
                approval.put("providerRequestId", frame.approval().providerRequestId());
                approval.put("operation", frame.approval().operation());
                approval.put("description", frame.approval().description());
            }
            root.put("result", frame.result() == null ? null : frame.result().name()); root.put("summary", frame.summary());
            root.put("cleanupConfirmed", frame.cleanupConfirmed());
            validUnicode(root);
            String json = mapper.writeValueAsString(root); bounded(json); return json;
        } catch (IllegalArgumentException bad) { throw bad; }
        catch (Exception bad) { throw new IllegalArgumentException("Remote frame cannot be encoded"); }
    }
    public Frame decode(String json) {
        bounded(json);
        try {
            JsonNode node = mapper.readTree(json);
            if (!node.isObject()) throw new IllegalArgumentException();
            validUnicode(node);
            Set<String> fields = new HashSet<>(); node.fieldNames().forEachRemaining(fields::add);
            if (!FIELDS.equals(fields) || !node.get("sequence").isIntegralNumber() || !node.get("sequence").canConvertToLong()
                    || !node.get("kind").isTextual() || !node.get("cleanupConfirmed").isBoolean()) throw new IllegalArgumentException();
            FrameKind kind = FrameKind.valueOf(node.get("kind").textValue());
            EventType type = text(node.get("eventType")) == null ? null : EventType.valueOf(text(node.get("eventType")));
            EventPayload payload = null;
            if (!node.get("payload").isNull()) {
                if (type == null) throw new IllegalArgumentException();
                validatePayload(type,node.get("payload"));
                payload = switch (type) {
                    case TEXT_DELTA -> mapper.treeToValue(node.get("payload"), EventPayload.TextDelta.class);
                    case TOOL_UPDATED -> mapper.treeToValue(node.get("payload"), EventPayload.ToolUpdated.class);
                    case ARTIFACT -> mapper.treeToValue(node.get("payload"), EventPayload.Artifact.class);
                    case MODEL_USAGE -> mapper.treeToValue(node.get("payload"), EventPayload.ModelUsage.class);
                    default -> throw new IllegalArgumentException();
                };
            }
            RuntimeApproval approval = null;
            JsonNode approvalNode = node.get("approval");
            if (!approvalNode.isNull()) {
                exact(approvalNode,Set.of("providerRequestId","operation","description"));
                texts(approvalNode,"providerRequestId","operation","description");
                approval = new RuntimeApproval(approvalNode.get("providerRequestId").textValue(),
                        approvalNode.get("operation").textValue(), approvalNode.get("description").textValue());
            }
            String result = text(node.get("result"));
            return new Frame(node.get("sequence").longValue(), kind, type, payload, approval,
                    result == null ? null : RunState.valueOf(result), text(node.get("summary")), node.get("cleanupConfirmed").booleanValue());
        } catch (Exception bad) { throw new IllegalArgumentException("Invalid remote frame"); }
    }
    private static void validatePayload(EventType type,JsonNode node) {
        switch(type) {
            case TEXT_DELTA -> { exact(node,Set.of("text")); texts(node,"text"); }
            case TOOL_UPDATED -> {
                exact(node,Set.of("itemId","tool","status","detail","output","exitCode","truncated"));
                texts(node,"itemId","tool","status","detail","output"); bool(node,"truncated");
                JsonNode exit=node.get("exitCode");
                if(!exit.isNull()&&(!exit.isIntegralNumber()||!exit.canConvertToInt())) throw new IllegalArgumentException();
            }
            case ARTIFACT -> {
                exact(node,Set.of("name","mediaType","content","truncated","provenance"));
                texts(node,"name","mediaType","content","provenance"); bool(node,"truncated");
            }
            case MODEL_USAGE -> {
                exact(node,Set.of("turn","promptTokens","completionTokens","totalTokens","cumulativeTokens"));
                for(String field:Set.of("turn","promptTokens","completionTokens","totalTokens","cumulativeTokens")) {
                    JsonNode number=node.get(field);
                    if(!number.isIntegralNumber()||!number.canConvertToLong()||(field.equals("turn")&&!number.canConvertToInt())) throw new IllegalArgumentException();
                }
            }
            default -> throw new IllegalArgumentException();
        }
    }
    private static void exact(JsonNode node,Set<String> expected) {
        if(!node.isObject()) throw new IllegalArgumentException();
        Set<String> fields=new HashSet<>();node.fieldNames().forEachRemaining(fields::add);
        if(!fields.equals(expected)) throw new IllegalArgumentException();
    }
    private static void texts(JsonNode node,String...fields) {
        for(String field:fields) if(!node.get(field).isTextual()) throw new IllegalArgumentException();
    }
    private static void bool(JsonNode node,String field) { if(!node.get(field).isBoolean()) throw new IllegalArgumentException(); }
    private static String text(JsonNode node) {
        if (node == null || (!node.isNull() && !node.isTextual())) throw new IllegalArgumentException();
        return node.isNull() ? null : node.textValue();
    }
    private static void validUnicode(JsonNode node) {
        if (node.isTextual()) validUnicode(node.textValue());
        if (node.isObject()) node.fieldNames().forEachRemaining(RemoteFrameCodec::validUnicode);
        if (node.isContainerNode()) node.forEach(RemoteFrameCodec::validUnicode);
    }
    private static void validUnicode(String value) {
        // UTF-8/JDBC replace isolated UTF-16 surrogates, changing canonical evidence and its hash.
        for (int i=0;i<value.length();i++) {
            char character=value.charAt(i);
            if (Character.isHighSurrogate(character)) {
                if (++i>=value.length() || !Character.isLowSurrogate(value.charAt(i)))
                    throw new IllegalArgumentException("Remote frame contains invalid Unicode");
            } else if (Character.isLowSurrogate(character)) {
                throw new IllegalArgumentException("Remote frame contains invalid Unicode");
            }
        }
    }
    private static void bounded(String json) {
        if (json == null) throw new IllegalArgumentException("Remote frame exceeds its byte limit");
        validUnicode(json);
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_FRAME_BYTES) throw new IllegalArgumentException("Remote frame exceeds its byte limit");
    }
}
