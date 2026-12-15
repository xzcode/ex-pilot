package io.execvori.runtime.nativeapi;

import com.fasterxml.jackson.databind.JsonNode;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.RunImage;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/** A single synchronous model turn. Tools are returned only after a complete, accounted response. */
public interface NativeModel extends AutoCloseable {
    record ToolCall(String id, String name, String arguments) {
        public ToolCall {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(arguments, "arguments");
        }
    }

    record ToolDefinition(String name, String description, JsonNode parameters) {
        public ToolDefinition {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(description, "description");
            parameters = Objects.requireNonNull(parameters, "parameters").deepCopy();
        }
        @Override public JsonNode parameters() { return parameters.deepCopy(); }
    }

    record Message(String role, String content, List<ToolCall> toolCalls, String toolCallId) {
        public Message {
            Objects.requireNonNull(role, "role");
            toolCalls = List.copyOf(Objects.requireNonNull(toolCalls, "toolCalls"));
        }
    }

    record Usage(long promptTokens, long completionTokens, long totalTokens) {
        public Usage {
            if (promptTokens < 0 || completionTokens < 0 || totalTokens < 0
                    || promptTokens > Long.MAX_VALUE - completionTokens
                    || promptTokens + completionTokens != totalTokens) {
                throw new IllegalArgumentException("Invalid model token accounting");
            }
        }
    }

    record Turn(String text, List<ToolCall> toolCalls, Usage usage) {
        public Turn {
            Objects.requireNonNull(text, "text");
            toolCalls = List.copyOf(Objects.requireNonNull(toolCalls, "toolCalls"));
            Objects.requireNonNull(usage, "usage");
        }
    }

    Turn stream(List<Message> messages, List<ToolDefinition> tools, int maxCompletionTokens,
                Consumer<String> textDelta, CancellationToken cancellation);

    /** Images belong to the original user task, not the subsequent tool/assistant messages. */
    default Turn streamWithImages(List<Message> messages, List<RunImage> images, List<ToolDefinition> tools,
                                  int maxCompletionTokens, Consumer<String> textDelta, CancellationToken cancellation) {
        if (!images.isEmpty()) throw new UnsupportedOperationException("This native model transport does not support images");
        return stream(messages, tools, maxCompletionTokens, textDelta, cancellation);
    }

    /** Stops owned local HTTP activity; this is not an acknowledgment from the remote provider. */
    @Override void close();
}
