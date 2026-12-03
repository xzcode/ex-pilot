package io.execvori.control;

import io.execvori.domain.Workflow;
import io.execvori.domain.WorkflowNodeInput;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Deliberately small, bounded JSON subset. Model text cannot carry session, runtime or permission IDs. */
final class WorkflowPlanParser {
    static final int MAX_OUTPUT_CHARS = 2_200_000;
    record Task(String key, String prompt, List<String> dependsOn) { }
    record Draft(String name, List<Task> nodes) { }

    static Draft parse(String output) {
        if (output == null || output.isBlank() || output.length() > MAX_OUTPUT_CHARS)
            throw new IllegalArgumentException("Planner output must be a bounded JSON object");
        Parser parser = new Parser(output);
        Object parsed = parser.value(0);
        parser.space();
        if (parser.position != output.length()) throw invalid();
        Map<?, ?> root = object(parsed, Set.of("name", "nodes"));
        String name = string(root.get("name"), 256);
        List<?> nodes = array(root.get("nodes"), 128);
        if (nodes.isEmpty()) throw new IllegalArgumentException("The planner must produce at least one task");
        List<Task> tasks = new ArrayList<>();
        List<WorkflowNodeInput> validation = new ArrayList<>();
        for (Object raw : nodes) {
            Map<?, ?> task = object(raw, Set.of("key", "prompt", "dependsOn"));
            String key = string(task.get("key"), 64), prompt = string(task.get("prompt"), 16_384);
            List<String> dependencies = array(task.get("dependsOn"), 127).stream()
                    .map(value -> string(value, 64)).toList();
            tasks.add(new Task(key, prompt, dependencies));
            validation.add(new WorkflowNodeInput(key, new UUID(0, validation.size() + 1L), prompt, "normal", dependencies));
        }
        Workflow.validateInputs(name, 1, validation);
        return new Draft(name, List.copyOf(tasks));
    }

    private static Map<?, ?> object(Object value, Set<String> keys) {
        if (!(value instanceof Map<?, ?> object) || !object.keySet().equals(keys)) throw invalid();
        return object;
    }
    private static List<?> array(Object value, int max) {
        if (!(value instanceof List<?> array) || array.size() > max) throw invalid();
        return array;
    }
    private static String string(Object value, int max) {
        if (!(value instanceof String text) || text.isBlank() || text.length() > max || text.indexOf('\0') >= 0) throw invalid();
        return text;
    }
    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Planner output must be exactly {name,nodes:[{key,prompt,dependsOn}]} JSON; no fences, extra fields or duplicate keys");
    }

    private static final class Parser {
        private final String text;
        private int position;
        private int values;
        Parser(String text) { this.text = text; }
        private void space() {
            while (position < text.length() && " \n\r\t".indexOf(text.charAt(position)) >= 0) position++;
        }
        private Object value(int depth) {
            if (depth > 5 || ++values > 20_000) throw invalid();
            space();
            if (position == text.length()) throw invalid();
            char first = text.charAt(position++);
            if (first == '"') return quoted();
            if (first == '{') {
                Map<String, Object> object = new LinkedHashMap<>();
                space();
                if (take('}')) return object;
                do {
                    space();
                    if (!take('"')) throw invalid();
                    String key = quoted();
                    space();
                    if (!take(':') || object.containsKey(key)) throw invalid();
                    object.put(key, value(depth + 1));
                    space();
                    if (take('}')) return object;
                } while (take(','));
                throw invalid();
            }
            if (first == '[') {
                List<Object> array = new ArrayList<>();
                space();
                if (take(']')) return array;
                do {
                    if (array.size() >= 128) throw invalid();
                    array.add(value(depth + 1));
                    space();
                    if (take(']')) return array;
                } while (take(','));
                throw invalid();
            }
            throw invalid();
        }
        private boolean take(char expected) {
            if (position == text.length() || text.charAt(position) != expected) return false;
            position++;
            return true;
        }
        private String quoted() {
            StringBuilder value = new StringBuilder();
            while (position < text.length()) {
                char next = text.charAt(position++);
                if (next == '"') {
                    String result = value.toString();
                    for (int i = 0; i < result.length(); i++) {
                        char ch = result.charAt(i);
                        if (Character.isHighSurrogate(ch)) {
                            if (++i == result.length() || !Character.isLowSurrogate(result.charAt(i))) throw invalid();
                        } else if (Character.isLowSurrogate(ch)) throw invalid();
                    }
                    return result;
                }
                if (next < 0x20) throw invalid();
                if (next == '\\') {
                    if (position == text.length()) throw invalid();
                    next = text.charAt(position++);
                    next = switch (next) {
                        case '"', '\\', '/' -> next;
                        case 'b' -> '\b'; case 'f' -> '\f'; case 'n' -> '\n'; case 'r' -> '\r'; case 't' -> '\t';
                        case 'u' -> unicode();
                        default -> throw invalid();
                    };
                }
                value.append(next);
                if (value.length() > 16_384) throw invalid();
            }
            throw invalid();
        }
        private char unicode() {
            if (position + 4 > text.length()) throw invalid();
            int value = 0;
            for (int i = 0; i < 4; i++) {
                char ch = text.charAt(position++);
                int digit = ch >= '0' && ch <= '9' ? ch - '0' : ch >= 'A' && ch <= 'F' ? ch - 'A' + 10
                        : ch >= 'a' && ch <= 'f' ? ch - 'a' + 10 : -1;
                if (digit < 0) throw invalid();
                value = value * 16 + digit;
            }
            return (char) value;
        }
    }
}
