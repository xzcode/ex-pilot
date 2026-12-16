package io.execvori.runtime.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** A real child process speaking a deterministic protocol. It never calls a model or uses credentials. */
public final class CodexProcessFixture {
    private static final String THREAD = "test-thread";
    private static final String TURN = "test-turn";
    private static final AtomicBoolean STOP = new AtomicBoolean();
    private static final ArrayBlockingQueue<JsonNode> REPLIES = new ArrayBlockingQueue<>(8);
    private static Process child;
    private static String mode;
    private static Path workspace;

    public static void main(String[] args) throws Exception {
        mode = args[0];
        workspace = Path.of(args[1]);
        if (mode.equals("child")) {
            Files.writeString(workspace.resolve("descendant.pid"), Long.toString(ProcessHandle.current().pid()));
            for (;;) { Files.writeString(workspace.resolve("child-heartbeat"), Long.toString(System.nanoTime())); Thread.sleep(30); }
        }
        if (Arrays.asList(args).contains("--version")) { System.out.println("codex-cli 0.172.0-alpha.2"); return; }
        if (Arrays.asList(args).contains("login")) { System.out.println("Logged in using ChatGPT"); return; }
        Files.writeString(workspace.resolve("provider.pid"), Long.toString(ProcessHandle.current().pid()));
        if (!Arrays.asList(args).contains("--stdio")) throw new IllegalArgumentException("Fixture requires stdio");
        Runtime.getRuntime().addShutdownHook(new Thread(() -> { STOP.set(true); if (child != null) child.destroyForcibly(); }));
        try (BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            for (String line; (line = input.readLine()) != null;) {
                JsonNode message = JsonRpcProcess.JSON.readTree(line);
                if (!message.has("method")) { REPLIES.put(message); continue; }
                String method = message.path("method").asText();
                JsonNode params = message.path("params");
                switch (method) {
                    case "initialize" -> result(message, obj().put("userAgent", "codex-cli 0.172.0-alpha.2"));
                    case "initialized" -> { }
                    case "config/read" -> {
                        ObjectNode config = obj().put("web_search", "disabled").put("approvals_reviewer", "guardian_subagent");
                        config.putObject("features").put("apps", false).put("plugins", false);
                        config.putObject("mcp_servers").putObject("inherited.server").put("enabled", true).put("token", "PRIVATE_TEST_CONFIG_VALUE");
                        result(message, obj().set("config", config));
                    }
                    case "skills/list" -> {
                        ObjectNode response = obj();
                        ObjectNode entry = response.putArray("data").addObject().put("cwd", workspace.toString());
                        entry.putArray("errors");
                        entry.putArray("skills").addObject().put("path", workspace.resolve("skill.md").toString()).put("enabled", true);
                        result(message, response);
                    }
                    case "thread/start" -> {
                        JsonNode policy = params.path("config");
                        if (policy.path("mcp_servers").path("inherited.server").path("enabled").asBoolean(true)
                                || policy.path("skills").path("config").get(0).path("enabled").asBoolean(true)
                                || params.has("approvalsReviewer")) {
                            result(message, obj());
                            break;
                        }
                        ObjectNode response = obj().put("cwd", workspace.toString()).put("approvalPolicy", "on-request")
                                .put("approvalsReviewer", "guardian_subagent").put("model", "test-model");
                        response.putObject("thread").put("id", THREAD);
                        ObjectNode sandbox = IsolationPolicy.sandbox(workspace);
                        if (mode.equals("sandbox-escape")) sandbox.putArray("writableRoots").add(workspace.getParent().toString());
                        response.set("sandbox", sandbox);
                        result(message, response);
                    }
                    case "mcpServerStatus/list" -> {
                        ObjectNode response = obj().putNull("nextCursor");
                        if (mode.equals("unsafe-mcp")) response.putArray("data").addObject().put("runtimeStatus", "connected");
                        else response.putArray("data").addObject().put("runtimeStatus", "disabled");
                        result(message, response);
                    }
                    case "turn/start" -> {
                        if (mode.equals("image-input")) {
                            var items = params.path("input");
                            if (items.size() != 2 || !"text".equals(items.get(0).path("type").asText())
                                    || !"image".equals(items.get(1).path("type").asText()))
                                throw new IllegalArgumentException("Fixture requires structured image input");
                            String image = items.get(1).path("url").asText();
                            if (!image.startsWith("data:image/png;base64,") && !image.startsWith("data:image/jpeg;base64,"))
                                throw new IllegalArgumentException("Missing inline raster image");
                            byte[] original = java.util.Base64.getDecoder().decode(image.substring(image.indexOf(',')+1));
                            Files.writeString(workspace.resolve("image-sha256"), java.util.HexFormat.of().formatHex(
                                    java.security.MessageDigest.getInstance("SHA-256").digest(original)));
                        }
                        Files.writeString(workspace.resolve("turn-started"), "yes");
                        ObjectNode response = obj(); response.putObject("turn").put("id", TURN).put("status", "inProgress");
                        result(message, response);
                        Thread.ofVirtual().start(() -> {
                            try { execute(); }
                            catch (Exception failure) { try { complete("failed"); } catch (Exception ignored) { } }
                        });
                    }
                    case "turn/interrupt" -> { STOP.set(true); result(message, obj()); }
                    default -> throw new IllegalArgumentException("Unknown fixture method");
                }
            }
        } finally {
            STOP.set(true);
            Files.writeString(workspace.resolve("eof-observed"), "yes");
            if (child != null) { child.destroyForcibly(); child.waitFor(2, TimeUnit.SECONDS); }
        }
    }

    private static void execute() throws Exception {
        ObjectNode started = scoped(); started.putObject("turn").put("id", TURN).put("status", "inProgress");
        notice("turn/started", started);
        switch (mode) {
            case "exit" -> { Runtime.getRuntime().halt(23); return; }
            case "failed" -> { complete("failed"); return; }
            case "bad-thread" -> {
                notice("item/started", scoped().put("threadId", "wrong-thread").set("item", messageItem())); return;
            }
            case "unknown-item" -> { notice("item/agentMessage/delta", scoped().put("itemId", "never-started").put("delta", "bad")); return; }
            case "malformed" -> { synchronized (CodexProcessFixture.class) { System.out.println("{not-json"); System.out.flush(); } return; }
            case "oversized" -> { synchronized (CodexProcessFixture.class) { System.out.println("x".repeat(JsonRpcProcess.MAX_LINE_BYTES + 1)); System.out.flush(); } return; }
            case "unknown-request" -> {
                ObjectNode unknown = obj().put("id", "unknown-1").put("method", "item/tool/call"); unknown.set("params", scoped()); send(unknown); return;
            }
            case "wait", "descendant" -> {
                if (mode.equals("descendant")) child = new ProcessBuilder(javaCommand("child", workspace)).start();
                notice("item/started", scoped().set("item", messageItem()));
                notice("item/agentMessage/delta", scoped().put("itemId", "message").put("delta", "waiting"));
                while (!STOP.get()) Thread.sleep(20);
                complete("interrupted"); return;
            }
            default -> { }
        }
        ObjectNode command = obj().put("id", "command").put("type", "commandExecution").put("command", "fixture-test")
                .put("cwd", workspace.toString()).put("status", "inProgress").putNull("aggregatedOutput").putNull("exitCode");
        notice("item/started", scoped().set("item", command));
        if (mode.equals("command-approval")) {
            ObjectNode request = obj().put("id", 53).put("method", "item/commandExecution/requestApproval");
            request.set("params", scoped().put("itemId", "command").put("cwd", workspace.toString()).put("command", "fixture-test"));
            send(request);
            JsonNode reply = REPLIES.poll(5, TimeUnit.SECONDS);
            boolean denied = reply != null && reply.path("id").isInt() && reply.path("id").intValue() == 53
                    && "decline".equals(reply.path("result").path("decision").asText());
            Files.writeString(workspace.resolve("command-denied"), Boolean.toString(denied));
            complete("failed"); return;
        }
        String output = mode.equals("large-output") ? "汉".repeat(40000) : "fixture test passed\n";
        ObjectNode finishedCommand = command.deepCopy().put("status", "completed").put("aggregatedOutput", output).put("exitCode", 0);
        notice("item/completed", scoped().set("item", finishedCommand));
        ObjectNode file = obj().put("id", "file").put("type", "fileChange").put("status", "inProgress");
        ObjectNode change = file.putArray("changes").addObject().put("path", workspace.resolve("result.txt").toString()).put("diff", "+fixture result\n");
        change.putObject("kind").put("type", "add");
        if (mode.equals("outside-approval")) change.put("path", workspace.getParent().resolve("outside.txt").toString());
        notice("item/started", scoped().set("item", file));
        if (mode.equals("approval") || mode.equals("outside-approval")) {
            ObjectNode request = obj().put("id", "53").put("method", "item/fileChange/requestApproval");
            request.set("params", scoped().put("itemId", "file")); send(request);
            JsonNode reply = REPLIES.poll(5, TimeUnit.SECONDS);
            if (reply == null || !reply.path("id").isTextual() || !"53".equals(reply.path("id").asText())) { complete("failed"); return; }
            if (!"accept".equals(reply.path("result").path("decision").asText())) { complete("failed"); return; }
        }
        Files.writeString(workspace.resolve("result.txt"), "fixture result\n");
        notice("item/completed", scoped().set("item", file.deepCopy().put("status", "completed")));
        notice("turn/diff/updated", scoped().put("diff", "diff --git a/result.txt b/result.txt\n+fixture result\n"));
        notice("item/started", scoped().set("item", messageItem()));
        notice("item/agentMessage/delta", scoped().put("itemId", "message").put("delta", "fixture completed"));
        notice("item/completed", scoped().set("item", messageItem().put("text", "fixture completed")));
        complete("completed");
    }

    static List<String> javaCommand(String mode, Path workspace) {
        return List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                System.getProperty("java.class.path"), CodexProcessFixture.class.getName(), mode, workspace.toString());
    }
    private static ObjectNode obj() { return JsonRpcProcess.JSON.createObjectNode(); }
    private static ObjectNode scoped() { return obj().put("threadId", THREAD).put("turnId", TURN); }
    private static ObjectNode messageItem() { return obj().put("id", "message").put("type", "agentMessage").put("text", ""); }
    private static void complete(String status) throws Exception { ObjectNode p = scoped(); p.putObject("turn").put("id", TURN).put("status", status); notice("turn/completed", p); }
    private static void notice(String method, ObjectNode params) throws Exception { send(obj().put("method", method).set("params", params)); }
    private static void result(JsonNode request, ObjectNode value) throws Exception { ObjectNode r = obj(); r.set("id", request.path("id")); r.set("result", value); send(r); }
    private static synchronized void send(JsonNode value) throws Exception { System.out.println(JsonRpcProcess.JSON.writeValueAsString(value)); System.out.flush(); }
}
