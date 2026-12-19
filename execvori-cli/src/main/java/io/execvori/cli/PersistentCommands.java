package io.execvori.cli;

import java.io.IOException;
import java.io.PrintWriter;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Maps explicit command arguments to the local control API. */
final class PersistentCommands {
    private final URI server;

    PersistentCommands(URI server) {
        this.server = server;
    }

    int run(String[] args, PrintWriter out, PrintWriter err) {
        Request request = parse(args);
        try (ControlClient client = new ControlClient(server)) {
            return request.watch() ? client.watch(request.path(), out, err)
                    : client.request(request.method(), request.path(), request.json(), request.rawText(),
                            request.idempotencyKey(), out, err);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            err.println("Operation interrupted.");
            return 1;
        } catch (IOException exception) {
            err.println("Local server request failed: " + exception.getClass().getSimpleName());
            if (request.idempotencyKey() != null) {
                err.println("The response is unconfirmed. Repeat the same command with the same --idempotency-key to retrieve its result.");
            } else if (request.method().equals("POST") && request.path().startsWith("/api/v1/teams")) {
                err.println("The team change outcome is unconfirmed. Read the team and its audit before submitting another change.");
            }
            return 1;
        }
    }

    private static Request parse(String[] args) {
        if (args.length < 2) {
            throw new IllegalArgumentException("A subcommand is required; run help for usage");
        }
        return switch (args[0]) {
            case "system" -> {
                requireLength(args, 2);
                if (!"info".equals(args[1])) throw new IllegalArgumentException("Use system info");
                yield get("/api/v1/system/info");
            }
            case "runtimes" -> {
                requireLength(args, 2);
                if (!"status".equals(args[1])) {
                    throw new IllegalArgumentException("Use runtimes status for server availability");
                }
                yield get("/api/v1/runtimes/status");
            }
            case "projects" -> projects(args);
            case "sessions" -> sessions(args);
            case "runs" -> runs(args);
            case "workflows" -> workflows(args);
            case "workers" -> workers(args);
            case "access" -> access(args);
            case "engineering" -> engineering(args);
            case "teams" -> teams(args);
            case "approvals" -> approvals(args);
            default -> throw new IllegalArgumentException("Unknown command");
        };
    }

    private static Request teams(String[] args) {
        String root = "/api/v1/teams";
        return switch (args[1]) {
            case "list" -> {
                Map<String, String> options = options(args, 2, Set.of("--limit", "--offset"));
                yield get(root + "?" + pagination(options));
            }
            case "create" -> {
                Map<String, String> options = options(args, 2, Set.of("--file"));
                yield post(root, jsonFile(required(options, "--file"), "team"));
            }
            case "show", "projects", "workers" -> {
                requireLength(args, 3);
                yield get(root + "/" + uuid(args[2]) + (args[1].equals("show") ? "" : "/" + args[1]));
            }
            case "members", "audit" -> {
                if (args.length < 3) throw new IllegalArgumentException("A team ID is required");
                Map<String, String> options = options(args, 3, Set.of("--limit", "--offset"));
                yield get(root + "/" + uuid(args[2]) + "/" + args[1] + "?" + pagination(options));
            }
            case "usage" -> {
                if (args.length < 3) throw new IllegalArgumentException("A team ID is required");
                Map<String, String> options = options(args, 3, Set.of("--from", "--to", "--limit", "--offset"));
                Instant from = usageInstant(required(options, "--from")), to = usageInstant(required(options, "--to"));
                if (!from.isBefore(to)) throw new IllegalArgumentException("--from must precede --to (exclusive)");
                yield get(root + "/" + uuid(args[2]) + "/usage?from=" + URLEncoder.encode(from.toString(), StandardCharsets.UTF_8)
                        + "&to=" + URLEncoder.encode(to.toString(), StandardCharsets.UTF_8) + "&" + pagination(options));
            }
            case "update", "assign-project", "assign-worker", "member-add" -> {
                if (args.length < 3) throw new IllegalArgumentException("A team ID is required");
                Map<String, String> options = options(args, 3, Set.of("--file"));
                String collection = switch (args[1]) {
                    case "update" -> "policy";
                    case "assign-project" -> "projects";
                    case "assign-worker" -> "workers";
                    default -> "members";
                };
                yield post(root + "/" + uuid(args[2]) + "/" + collection, jsonFile(required(options, "--file"), "team"));
            }
            case "member-revoke", "invite" -> {
                if (args.length < 4) throw new IllegalArgumentException("A team ID and member ID are required");
                Map<String, String> options = options(args, 4, Set.of("--file"));
                String action = args[1].equals("invite") ? "invitations" : "revoke";
                yield post(root + "/" + uuid(args[2]) + "/members/" + uuid(args[3]) + "/" + action,
                        jsonFile(required(options, "--file"), "team"));
            }
            default -> throw new IllegalArgumentException("Unknown teams subcommand");
        };
    }

    private static Instant usageInstant(String value) {
        try { return Instant.parse(value); }
        catch (DateTimeParseException invalid) { throw new IllegalArgumentException("Usage dates require ISO-8601 instants with an offset"); }
    }

    private static Request access(String[] args) {
        return switch (args[1]) {
            case "gateway" -> {
                requireLength(args, 2);
                yield get("/api/v1/access/gateway");
            }
            case "invitations", "devices", "audit" -> {
                Map<String, String> options = options(args, 2, Set.of("--limit", "--offset"));
                yield get("/api/v1/access/" + args[1] + "?" + pagination(options));
            }
            case "invite" -> {
                Map<String, String> options = options(args, 2,
                        Set.of("--name", "--role", "--projects", "--ttl-seconds", "--session-seconds", "--allow-task-creation"),
                        Set.of("--allow-task-creation"));
                String role = required(options, "--role").toUpperCase(Locale.ROOT);
                if (!Set.of("VIEWER", "OPERATOR").contains(role)) {
                    throw new IllegalArgumentException("--role must be viewer or operator");
                }
                boolean allowTaskCreation = options.containsKey("--allow-task-creation");
                if (allowTaskCreation && !role.equals("OPERATOR"))
                    throw new IllegalArgumentException("--allow-task-creation requires --role operator");
                String[] supplied = required(options, "--projects").split(",", -1);
                if (supplied.length > 100) throw new IllegalArgumentException("--projects allows at most 100 explicit project IDs");
                List<String> projects = java.util.Arrays.stream(supplied).map(String::strip).map(PersistentCommands::uuid).toList();
                if (Set.copyOf(projects).size() != projects.size()) {
                    throw new IllegalArgumentException("--projects must not contain duplicate project IDs");
                }
                long ttl = nonnegative(options.getOrDefault("--ttl-seconds", "600"), "--ttl-seconds");
                long session = nonnegative(options.getOrDefault("--session-seconds", "86400"), "--session-seconds");
                if (ttl < 30 || ttl > 3600) throw new IllegalArgumentException("--ttl-seconds must be 30..3600");
                if (session < 60 || session > 604800) throw new IllegalArgumentException("--session-seconds must be 60..604800");
                var invitation = new java.util.LinkedHashMap<String, Object>();
                invitation.put("name", required(options, "--name")); invitation.put("role", role);
                invitation.put("projectIds", projects); invitation.put("ttlSeconds", ttl); invitation.put("sessionSeconds", session);
                if (allowTaskCreation) invitation.put("allowTaskCreation", true);
                yield post("/api/v1/access/invitations", json(invitation));
            }
            case "revoke", "revoke-invitation" -> {
                requireLength(args, 3);
                String kind = "revoke".equals(args[1]) ? "devices" : "invitations";
                yield post("/api/v1/access/" + kind + "/" + uuid(args[2]) + "/revoke", "{}");
            }
            default -> throw new IllegalArgumentException("Unknown access subcommand");
        };
    }

    private static Request engineering(String[] args) {
        String root = "/api/v1/engineering";
        return switch (args[1]) {
            case "profiles" -> {
                requireLength(args, 2);
                yield get(root + "/profiles");
            }
            case "list", "milestones" -> {
                Map<String, String> options = options(args, 2, Set.of("--project", "--limit", "--offset"));
                String collection = args[1].equals("list") ? "executions" : "milestones";
                yield get(root + "/" + collection + "?projectId=" + uuid(required(options, "--project"))
                        + "&" + pagination(options));
            }
            case "submit", "milestone-create" -> {
                Map<String, String> options = options(args, 2, Set.of("--file", "--idempotency-key"));
                required(options, "--idempotency-key");
                String collection = args[1].equals("submit") ? "executions" : "milestones";
                yield post(root + "/" + collection, jsonFile(required(options, "--file"), "engineering"),
                        idempotencyKey(options));
            }
            case "show", "evidence", "reviews", "cancel", "reconciliations", "milestone", "milestone-history" -> {
                requireLength(args, 3);
                String id = uuid(args[2]);
                yield switch (args[1]) {
                    case "milestone" -> get(root + "/milestones/" + id);
                    case "milestone-history" -> get(root + "/milestones/" + id + "/history");
                    case "show" -> get(root + "/executions/" + id);
                    case "cancel" -> post(root + "/executions/" + id + "/cancel", "{}");
                    default -> get(root + "/executions/" + id + "/" + args[1]);
                };
            }
            case "review", "milestone-accept" -> {
                if (args.length < 3) throw new IllegalArgumentException("An engineering identifier is required");
                Map<String, String> options = options(args, 3, Set.of("--file"));
                String path = args[1].equals("review") ? "/executions/" + uuid(args[2]) + "/review"
                        : "/milestones/" + uuid(args[2]) + "/accept";
                yield post(root + path, jsonFile(required(options, "--file"), "engineering"));
            }
            case "reconcile" -> {
                if (args.length < 3) throw new IllegalArgumentException("An engineering execution ID is required");
                Set<String> flags = Set.of("--confirm-stopped", "--confirm-target-reviewed");
                Map<String, String> options = options(args, 3,
                        Set.of("--confirm-stopped", "--confirm-target-reviewed", "--notes"), flags);
                if (!options.keySet().containsAll(flags)) {
                    throw new IllegalArgumentException("--confirm-stopped and --confirm-target-reviewed are required after inspecting the process and external target");
                }
                yield post(root + "/executions/" + uuid(args[2]) + "/reconcile", json(Map.of(
                        "confirmedStopped", true, "confirmedTargetReviewed", true, "notes", required(options, "--notes"))));
            }
            default -> throw new IllegalArgumentException("Unknown engineering subcommand");
        };
    }

    private static Request workers(String[] args) {
        return switch (args[1]) {
            case "list" -> {
                Map<String, String> options = options(args, 2, Set.of("--limit", "--offset"));
                yield get("/api/v1/workers?" + pagination(options));
            }
            case "gateway" -> {
                requireLength(args, 2);
                yield get("/api/v1/workers/gateway");
            }
            case "show", "revoke" -> {
                requireLength(args, 3);
                String path = "/api/v1/workers/" + uuid(args[2]);
                yield "revoke".equals(args[1]) ? post(path + "/revoke", "{}") : get(path);
            }
            case "enroll" -> {
                Map<String, String> options = options(args, 2, Set.of("--name", "--ttl-seconds"));
                long ttl = nonnegative(options.getOrDefault("--ttl-seconds", "600"), "--ttl-seconds");
                if (ttl < 30 || ttl > 3600) throw new IllegalArgumentException("--ttl-seconds must be 30..3600");
                yield post("/api/v1/workers/enrollments", json(Map.of("name", required(options, "--name"), "ttlSeconds", ttl)));
            }
            case "binding" -> {
                Map<String, String> options = options(args, 2, Set.of("--project"));
                yield get("/api/v1/projects/" + uuid(required(options, "--project")) + "/remote-binding");
            }
            case "bind" -> {
                Map<String, String> options = options(args, 2, Set.of("--project", "--worker", "--workspace", "--runtime"));
                String workspace = required(options, "--workspace");
                if (!workspace.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
                    throw new IllegalArgumentException("--workspace must be an opaque worker workspace identifier, not a path");
                }
                String runtime = required(options, "--runtime");
                if (!Set.of("stub", "native-api").contains(runtime)) {
                    throw new IllegalArgumentException("--runtime must be stub or native-api for remote execution");
                }
                yield post("/api/v1/projects/" + uuid(required(options, "--project")) + "/remote-binding",
                        json(Map.of("workerId", uuid(required(options, "--worker")), "workspaceId", workspace, "runtimeId", runtime)));
            }
            case "leases" -> {
                Map<String, String> options = options(args, 2, Set.of("--worker", "--limit", "--offset"));
                String worker = options.containsKey("--worker") ? "workerId=" + uuid(required(options, "--worker")) + "&" : "";
                yield get("/api/v1/worker-leases?" + worker + pagination(options));
            }
            case "lease" -> {
                requireLength(args, 3);
                yield get("/api/v1/worker-leases/" + uuid(args[2]));
            }
            case "reconcile" -> {
                if (args.length < 3) throw new IllegalArgumentException("A lease ID is required");
                Map<String, String> options = options(args, 3, Set.of("--confirm-stopped"), Set.of("--confirm-stopped"));
                if (!options.containsKey("--confirm-stopped")) {
                    throw new IllegalArgumentException("--confirm-stopped is required after checking the worker and its owned processes");
                }
                yield post("/api/v1/worker-leases/" + uuid(args[2]) + "/reconcile", json(Map.of("confirmedStopped", true)));
            }
            default -> throw new IllegalArgumentException("Unknown workers subcommand");
        };
    }

    private static Request projects(String[] args) {
        return switch (args[1]) {
            case "list" -> {
                Map<String, String> options = options(args, 2, Set.of("--limit", "--offset"));
                yield get("/api/v1/projects?" + pagination(options));
            }
            case "create" -> {
                Map<String, String> options = options(args, 2, Set.of("--name", "--workspace"));
                yield post("/api/v1/projects", json(Map.of("name", required(options, "--name"),
                        "workspace", required(options, "--workspace"))));
            }
            case "authorization", "revoke" -> {
                requireLength(args, 3);
                String path = "/api/v1/projects/" + uuid(args[2]) + "/execution-authorization";
                yield "revoke".equals(args[1]) ? post(path + "/revoke", "{}") : get(path);
            }
            case "context" -> {
                if (args.length < 3) throw new IllegalArgumentException("A project ID is required");
                Map<String, String> options = options(args, 3, Set.of("--runtime"));
                String runtime = options.getOrDefault("--runtime", "native-api");
                if (!runtime.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,99}")) {
                    throw new IllegalArgumentException("--runtime must be a bounded runtime identifier");
                }
                yield get("/api/v1/projects/" + uuid(args[2]) + "/runtime-context?runtimeId=" + runtime);
            }
            case "authorize" -> {
                if (args.length < 3) {
                    throw new IllegalArgumentException("A project ID is required");
                }
                Map<String, String> options = options(args, 3, Set.of("--workspace"));
                yield post("/api/v1/projects/" + uuid(args[2]) + "/execution-authorization",
                        json(Map.of("workspace", required(options, "--workspace"), "authorized", true)));
            }
            case "guard" -> {
                requireLength(args, 3);
                yield get("/api/v1/projects/" + uuid(args[2]) + "/execution-guard");
            }
            case "reconcile" -> {
                if (args.length < 3) {
                    throw new IllegalArgumentException("A project ID is required");
                }
                Map<String, String> options = options(args, 3, Set.of("--run", "--confirm-stopped"),
                        Set.of("--confirm-stopped"));
                if (!options.containsKey("--confirm-stopped")) {
                    throw new IllegalArgumentException("--confirm-stopped is required after verifying the provider and its child tools have stopped");
                }
                yield post("/api/v1/projects/" + uuid(args[2]) + "/execution-guard/reconcile",
                        json(Map.of("runId", uuid(required(options, "--run")), "confirmedStopped", true)));
            }
            default -> throw new IllegalArgumentException("Unknown projects subcommand");
        };
    }

    private static Request sessions(String[] args) {
        return switch (args[1]) {
            case "list" -> {
                Map<String, String> options = options(args, 2, Set.of("--project", "--limit", "--offset"));
                yield get("/api/v1/sessions?projectId=" + uuid(required(options, "--project")) + "&" + pagination(options));
            }
            case "create" -> {
                Map<String, String> options = options(args, 2, Set.of("--project", "--runtime"));
                yield post("/api/v1/sessions", json(Map.of("projectId", uuid(required(options, "--project")),
                        "runtimeId", options.getOrDefault("--runtime", "stub"))));
            }
            default -> throw new IllegalArgumentException("Unknown sessions subcommand");
        };
    }

    private static Request runs(String[] args) {
        return switch (args[1]) {
            case "list" -> {
                Map<String, String> options = options(args, 2, Set.of("--session", "--limit", "--offset"));
                String query = pagination(options);
                if (options.containsKey("--session")) {
                    query += "&sessionId=" + uuid(options.get("--session"));
                }
                yield get("/api/v1/runs?" + query);
            }
            case "start" -> {
                Map<String, String> options = options(args, 2, Set.of("--session", "--prompt", "--scenario", "--idempotency-key"));
                String scenario = options.getOrDefault("--scenario", "normal");
                if (!Set.of("normal", "approval", "wait").contains(scenario)) {
                    throw new IllegalArgumentException("--scenario must be normal, approval or wait");
                }
                yield post("/api/v1/runs", json(Map.of("sessionId", uuid(required(options, "--session")),
                        "prompt", required(options, "--prompt"), "scenario", scenario)), idempotencyKey(options));
            }
            case "show", "cancel", "pause", "checkpoint" -> {
                requireLength(args, 3);
                String path = "/api/v1/runs/" + uuid(args[2]);
                yield args[1].equals("show") ? get(path) : args[1].equals("checkpoint")
                        ? get(path + "/checkpoint") : post(path + "/" + args[1], "{}");
            }
            case "retry", "resume" -> {
                if (args.length < 3) throw new IllegalArgumentException("A run ID is required");
                boolean resume = args[1].equals("resume");
                Map<String, String> options = options(args, 3, resume
                        ? Set.of("--confirm-workspace-reviewed", "--idempotency-key") : Set.of("--idempotency-key"),
                        resume ? Set.of("--confirm-workspace-reviewed") : Set.of());
                if (resume && !options.containsKey("--confirm-workspace-reviewed")) {
                    throw new IllegalArgumentException("--confirm-workspace-reviewed is required after reviewing the current workspace and reconciling any retained execution guard");
                }
                yield post("/api/v1/runs/" + uuid(args[2]) + "/" + args[1],
                        resume ? json(Map.of("confirmWorkspaceReviewed", true)) : "{}", idempotencyKey(options));
            }
            case "events", "watch" -> {
                if (args.length < 3) {
                    throw new IllegalArgumentException("A run ID is required");
                }
                boolean watch = args[1].equals("watch");
                Map<String, String> options = options(args, 3, watch ? Set.of("--after") : Set.of("--after", "--limit"));
                String path = "/api/v1/runs/" + uuid(args[2]) + "/events" + (watch ? "/stream" : "")
                        + "?after=" + nonnegative(options.getOrDefault("--after", "0"), "--after");
                if (!watch) {
                    path += "&limit=" + limit(options);
                }
                yield new Request("GET", path, null, watch);
            }
            case "artifacts" -> {
                requireLength(args, 3);
                yield get("/api/v1/runs/" + uuid(args[2]) + "/artifacts");
            }
            case "artifact" -> {
                if (args.length != 4) {
                    throw new IllegalArgumentException("Usage: runs artifact RUN_ID ARTIFACT_ID");
                }
                yield new Request("GET", "/api/v1/runs/" + uuid(args[2]) + "/artifacts/" + uuid(args[3]) + "/content",
                        null, false, true);
            }
            default -> throw new IllegalArgumentException("Unknown runs subcommand");
        };
    }

    private static Request approvals(String[] args) {
        return switch (args[1]) {
            case "list" -> {
                Map<String, String> options = options(args, 2, Set.of("--run"));
                yield get("/api/v1/runs/" + uuid(required(options, "--run")) + "/approvals");
            }
            case "approve", "deny" -> {
                requireLength(args, 3);
                yield post("/api/v1/approvals/" + uuid(args[2]) + "/decision",
                        json(Map.of("approved", args[1].equals("approve"))));
            }
            default -> throw new IllegalArgumentException("Unknown approvals subcommand");
        };
    }

    private static Request workflows(String[] args) {
        return switch (args[1]) {
            case "list" -> {
                Map<String, String> options = options(args, 2, Set.of("--project", "--limit", "--offset"));
                yield get("/api/v1/workflows?projectId=" + uuid(required(options, "--project")) + "&" + pagination(options));
            }
            case "create" -> {
                Map<String, String> options = options(args, 2, Set.of("--file", "--idempotency-key"));
                required(options, "--idempotency-key");
                String key = idempotencyKey(options);
                yield post("/api/v1/workflows", workflowFile(required(options, "--file")), key);
            }
            case "show", "cancel", "evidence", "capture", "report", "history" -> {
                requireLength(args, 3);
                String path = "/api/v1/workflows/" + uuid(args[2]);
                yield switch (args[1]) {
                    case "show" -> get(path);
                    case "cancel" -> post(path + "/cancel", "{}");
                    case "capture" -> post(path + "/evidence", "{}");
                    case "report" -> new Request("GET", path + "/evidence/content", null, false, true);
                    case "history" -> get(path + "/evidence/history");
                    default -> get(path + "/evidence");
                };
            }
            default -> throw new IllegalArgumentException("Unknown workflows subcommand");
        };
    }

    private static String workflowFile(String filename) {
        return jsonFile(filename, "workflow");
    }

    private static String jsonFile(String filename, String label) {
        try (var input = Files.newInputStream(Path.of(filename))) {
            byte[] bytes = input.readNBytes(65_537);
            if (bytes.length == 0 || bytes.length > 65_536) {
                throw new IllegalArgumentException("The " + label + " JSON file must contain 1..65536 UTF-8 bytes");
            }
            String body = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            if (body.isBlank()) throw new IllegalArgumentException("The " + label + " JSON file is empty");
            return body;
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException("The " + label + " JSON file must use valid UTF-8");
        } catch (IOException unreadable) {
            throw new IllegalArgumentException("The " + label + " JSON file could not be read");
        }
    }

    private static Request get(String path) {
        return new Request("GET", path, null, false);
    }

    private static Request post(String path, String json) {
        return new Request("POST", path, json, false);
    }

    private static Request post(String path, String json, String idempotencyKey) {
        return new Request("POST", path, json, false, false, idempotencyKey);
    }

    private static String idempotencyKey(Map<String, String> options) {
        if (!options.containsKey("--idempotency-key")) return null;
        String value = required(options, "--idempotency-key");
        if (!value.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new IllegalArgumentException("--idempotency-key must contain 1..128 letters, digits, dots, underscores, colons or hyphens");
        }
        return value;
    }

    private static Map<String, String> options(String[] args, int start, Set<String> allowed) {
        return options(args, start, allowed, Set.of());
    }

    private static Map<String, String> options(String[] args, int start, Set<String> allowed, Set<String> flags) {
        Map<String, String> result = new LinkedHashMap<>();
        for (int index = start; index < args.length;) {
            String option = args[index++];
            if (!allowed.contains(option) || result.containsKey(option)
                    || (!flags.contains(option) && index >= args.length)) {
                throw new IllegalArgumentException("Unknown, duplicate or incomplete option: " + option);
            }
            result.put(option, flags.contains(option) ? "true" : args[index++]);
        }
        return result;
    }

    private static String required(Map<String, String> options, String key) {
        String value = options.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " requires a non-blank value");
        }
        return value;
    }

    private static String pagination(Map<String, String> options) {
        return "limit=" + limit(options) + "&offset=" + nonnegative(options.getOrDefault("--offset", "0"), "--offset");
    }

    private static long limit(Map<String, String> options) {
        long value = nonnegative(options.getOrDefault("--limit", "100"), "--limit");
        if (value < 1 || value > 1000) {
            throw new IllegalArgumentException("--limit must be 1..1000");
        }
        return value;
    }

    private static long nonnegative(String value, String name) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed < 0) {
                throw new NumberFormatException();
            }
            return parsed;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(name + " must be a nonnegative integer");
        }
    }

    private static String uuid(String value) {
        try {
            UUID parsed = UUID.fromString(value);
            if (!parsed.toString().equalsIgnoreCase(value)) {
                throw new IllegalArgumentException();
            }
            return parsed.toString();
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Expected a UUID identifier");
        }
    }

    private static void requireLength(String[] args, int length) {
        if (args.length != length) {
            throw new IllegalArgumentException("Expected exactly one identifier after " + args[1]);
        }
    }

    static String json(Map<String, ?> fields) {
        StringBuilder output = new StringBuilder("{");
        boolean first = true;
        for (var field : fields.entrySet()) {
            if (!first) {
                output.append(',');
            }
            first = false;
            quote(output, field.getKey());
            output.append(':');
            if (field.getValue() instanceof Boolean value) {
                output.append(value);
            } else if (field.getValue() instanceof Integer || field.getValue() instanceof Long) {
                output.append(field.getValue());
            } else if (field.getValue() instanceof String value) {
                quote(output, value);
            } else if (field.getValue() instanceof List<?> values) {
                output.append('[');
                for (int index = 0; index < values.size(); index++) {
                    if (!(values.get(index) instanceof String value)) {
                        throw new IllegalArgumentException("JSON arrays require string values");
                    }
                    if (index > 0) output.append(',');
                    quote(output, value);
                }
                output.append(']');
            } else {
                throw new IllegalArgumentException("Unsupported JSON field type");
            }
        }
        return output.append('}').toString();
    }

    private static void quote(StringBuilder output, String value) {
        output.append('"');
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '"' -> output.append("\\\"");
                case '\\' -> output.append("\\\\");
                case '\n' -> output.append("\\n");
                case '\r' -> output.append("\\r");
                case '\t' -> output.append("\\t");
                case '\b' -> output.append("\\b");
                case '\f' -> output.append("\\f");
                default -> {
                    if (character < 0x20 || Character.isSurrogate(character)) {
                        output.append("\\u");
                        String hex = Integer.toHexString(character);
                        output.append("0".repeat(4 - hex.length())).append(hex);
                    } else {
                        output.append(character);
                    }
                }
            }
        }
        output.append('"');
    }

    private record Request(String method, String path, String json, boolean watch, boolean rawText, String idempotencyKey) {
        Request(String method, String path, String json, boolean watch) {
            this(method, path, json, watch, false, null);
        }
        Request(String method, String path, String json, boolean watch, boolean rawText) {
            this(method, path, json, watch, rawText, null);
        }
    }
}
