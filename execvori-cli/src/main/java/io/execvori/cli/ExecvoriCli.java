package io.execvori.cli;

import io.execvori.control.DemoService;
import io.execvori.control.ProductInformation;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.EventPayload;
import java.io.PrintWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.stream.Collectors;

/** Framework-free CLI for exercising the same runtime facade as the local server. */
public final class ExecvoriCli {
    public static final String VERSION = ProductInformation.current().version();
    private static final String MILESTONE = ProductInformation.current().milestone();
    private static final String DEFAULT_PROMPT = "Verify the EX Pilot M0 runtime contract.";
    private final DemoService demos;

    public ExecvoriCli() {
        this(new DemoService());
    }

    public ExecvoriCli(DemoService demos) {
        this.demos = demos;
    }

    public static void main(String[] args) {
        int status = new ExecvoriCli().run(args,
                new PrintWriter(System.out, true, StandardCharsets.UTF_8),
                new PrintWriter(System.err, true, StandardCharsets.UTF_8));
        if (status != 0) {
            System.exit(status);
        }
    }

    /** Returns 0 on success, 2 for invalid usage, 1 for an execution failure. */
    public int run(String[] args, PrintWriter out, PrintWriter err) {
        try {
            URI server = ControlClient.DEFAULT_SERVER;
            boolean explicitServer = args.length > 0 && "--server".equals(args[0]);
            if (args.length > 0 && "--server".equals(args[0])) {
                if (args.length < 3) {
                    throw new IllegalArgumentException("Usage: --server <loopback-http-url> <command>");
                }
                server = ControlClient.validateServer(args[1]);
                args = Arrays.copyOfRange(args, 2, args.length);
            }
            if (args.length == 0) {
                printHelp(out);
                return 0;
            }
            switch (args[0]) {
                case "help", "--help", "-h" -> {
                    requireSingleArgument(args);
                    printHelp(out);
                }
                case "version", "--version", "-V" -> {
                    requireSingleArgument(args);
                    out.println("EX Pilot " + VERSION + " (" + MILESTONE + " candidate)");
                }
                case "runtimes" -> {
                    if (args.length == 2 && "status".equals(args[1])) {
                        return new PersistentCommands(server).run(args, out, err);
                    }
                    requireSingleArgument(args);
                    out.println("Built-in fixture runtimes (offline; use 'runtimes status' for server availability)");
                    out.println("ID\tNAME\tVERSION\tCAPABILITIES");
                    for (var runtime : demos.runtimes()) {
                        String capabilities = runtime.capabilities().stream().map(Enum::name)
                                .sorted().collect(Collectors.joining(","));
                        out.printf("%s\t%s\t%s\t%s%n", runtime.id(), runtime.name(), runtime.version(), capabilities);
                    }
                }
                case "demo" -> {
                    return runDemo(args, out);
                }
                case "doctor" -> {
                    requireSingleArgument(args);
                    out.println("EX Pilot " + VERSION + " (" + MILESTONE + " candidate)");
                    out.println("Java: " + Runtime.version());
                    out.println("Local demo storage: IN_MEMORY (not persisted)");
                    out.println("Persistent commands: local HTTP control server backed by SQLite.");
                    out.println("Available runtimes: " + demos.runtimes().stream().map(r -> r.id())
                            .collect(Collectors.joining(", ")));
                    out.println("External runtime availability: use 'runtimes status' with the running server.");
                    out.println("Codex is optional and requires an authorized project workspace before execution.");
                }
                case "storage" -> {
                    if (explicitServer) throw new IllegalArgumentException("Storage maintenance is offline; omit --server and stop the database owner");
                    return StorageCommands.run(args, out, err);
                }
                case "system", "projects", "sessions", "runs", "approvals", "workflows", "workers", "access", "engineering", "teams" -> {
                    return new PersistentCommands(server).run(args, out, err);
                }
                default -> throw new IllegalArgumentException("Unknown command: " + args[0]);
            }
            return 0;
        } catch (IllegalArgumentException exception) {
            err.println("Error: " + exception.getMessage());
            err.println("Run 'help' for usage.");
            return 2;
        } catch (RuntimeException exception) {
            err.println("Execution failed: " + exception.getClass().getSimpleName());
            return 1;
        } finally {
            out.flush();
            err.flush();
        }
    }

    private int runDemo(String[] args, PrintWriter out) {
        String prompt;
        if (args.length == 1) {
            prompt = DEFAULT_PROMPT;
        } else if (args.length == 3 && "--prompt".equals(args[1])) {
            prompt = args[2];
        } else {
            throw new IllegalArgumentException("Usage: demo [--prompt <text>]");
        }
        var result = demos.run(prompt);
        out.println("M0 deterministic stub demo; no model, shell commands, or persistent state.");
        out.println("Runtime: " + result.runtimeId());
        out.println("Run: " + result.run().id());
        for (var event : result.events()) {
            out.printf("[%d] %s%n", event.sequence(), event.type());
            if (event.payload() instanceof EventPayload.TextDelta text) {
                out.println(text.text());
            } else if (event.payload() instanceof EventPayload.RunFinished finished) {
                out.println(finished.summary());
            }
        }
        out.println("State: " + result.run().state());
        return result.run().state() == RunState.SUCCEEDED ? 0 : 1;
    }

    private static void requireSingleArgument(String[] args) {
        if (args.length != 1) {
            throw new IllegalArgumentException("Unexpected arguments: " + String.join(" ", Arrays.copyOfRange(args, 1, args.length)));
        }
    }

    private static void printHelp(PrintWriter out) {
        out.println("EX Pilot " + VERSION + " — local " + MILESTONE + " candidate command line");
        out.println("Usage: java -jar execvori-cli-" + VERSION + ".jar [--server URL] <command>");
        out.println();
        out.println("Commands:");
        out.println("  help, --help                 Show this help");
        out.println("  version, --version           Show version");
        out.println("  runtimes                     List built-in fixture runtime capabilities offline");
        out.println("  demo [--prompt <text>]        Run the deterministic in-memory stub");
        out.println("  doctor                       Show local runtime prerequisites");
        out.println();
        out.println("Offline data protection (stop every process using this database first):");
        out.println("  storage inspect --database PATH");
        out.println("  storage backup --database PATH --output NEW_BACKUP_PATH");
        out.println("  storage restore --backup PATH --sha256 SHA256 --output NEW_RECOVERY_PATH");
        out.println("Backups and recovery copies are quarantined: they cannot start tasks or restore old device access.");
        out.println("Restore creates an isolated copy for review/export; it never replaces or activates the original database.");
        out.println();
        out.println("Persistent commands (require the running local server):");
        out.println("  system info                  Show a redacted product/build/data compatibility summary");
        out.println("  teams list [--limit N] [--offset N]");
        out.println("  teams show|projects|workers TEAM_ID");
        out.println("  teams members|audit TEAM_ID [--limit N] [--offset N]");
        out.println("  teams create --file TEAM.json");
        out.println("  teams update|assign-project|assign-worker|member-add TEAM_ID --file REQUEST.json");
        out.println("  teams member-revoke|invite TEAM_ID MEMBER_ID --file REQUEST.json");
        out.println("  teams usage TEAM_ID --from ISO_INSTANT --to ISO_INSTANT [--limit N] [--offset N]");
        out.println("  runtimes status");
        out.println("  projects list [--limit N] [--offset N]");
        out.println("  projects create --name NAME --workspace PATH");
        out.println("  projects authorization ID");
        out.println("  projects context ID [--runtime native-api]");
        out.println("  projects authorize ID --workspace PATH");
        out.println("  projects revoke ID");
        out.println("  projects guard ID");
        out.println("  projects reconcile ID --run RUN_ID --confirm-stopped");
        out.println("  sessions list --project ID [--limit N] [--offset N]");
        out.println("  sessions create --project ID [--runtime stub|codex|claude-code|opencode|native-api|remote]");
        out.println("  workers gateway");
        out.println("  workers list [--limit N] [--offset N]");
        out.println("  workers show|revoke ID");
        out.println("  workers enroll --name NAME [--ttl-seconds 600]   Print a short-lived single-worker enrollment token");
        out.println("  workers binding --project ID");
        out.println("  workers bind --project ID --worker ID --workspace ALIAS --runtime stub|native-api");
        out.println("  workers leases [--worker ID] [--limit N] [--offset N]");
        out.println("  workers lease ID");
        out.println("  workers reconcile LEASE_ID --confirm-stopped");
        out.println("  access gateway");
        out.println("  access invitations|devices|audit [--limit N] [--offset N]");
        out.println("  access invite --name NAME --role viewer|operator --projects ID[,ID...] [--allow-task-creation] [--ttl-seconds 600] [--session-seconds 86400]");
        out.println("  access revoke DEVICE_ID");
        out.println("  access revoke-invitation INVITATION_ID");
        out.println("  workflows list --project ID [--limit N] [--offset N]");
        out.println("  workflows create --file PLAN.json --idempotency-key KEY");
        out.println("  workflows show ID");
        out.println("  workflows cancel ID");
        out.println("  workflows capture ID          Capture actual Git overlap and run evidence after all tasks stop");
        out.println("  workflows evidence ID         Read the latest saved evidence metadata and report");
        out.println("  workflows report ID           Read the saved UTF-8 report text");
        out.println("  workflows history ID          Read retained evidence captures");
        out.println("  engineering profiles");
        out.println("  engineering list|milestones --project ID [--limit N] [--offset N]");
        out.println("  engineering submit|milestone-create --file REQUEST.json --idempotency-key KEY");
        out.println("  engineering show|cancel|evidence|reviews|reconciliations ID");
        out.println("  engineering review ID --file REVIEW.json");
        out.println("  engineering milestone|milestone-history ID");
        out.println("  engineering milestone-accept ID --file ACCEPTANCE.json");
        out.println("  engineering reconcile ID --confirm-stopped --confirm-target-reviewed --notes TEXT");
        out.println("  runs list [--session ID] [--limit N] [--offset N]");
        out.println("  runs start --session ID --prompt TEXT [--scenario normal|approval|wait] [--idempotency-key KEY]");
        out.println("  runs show|cancel|pause|checkpoint ID");
        out.println("  runs retry ID [--idempotency-key KEY]");
        out.println("  runs resume ID --confirm-workspace-reviewed [--idempotency-key KEY]");
        out.println("  runs events ID [--after N] [--limit N]");
        out.println("  runs watch ID [--after N]");
        out.println("  runs artifacts ID");
        out.println("  runs artifact RUN_ID ARTIFACT_ID");
        out.println("  approvals list --run ID");
        out.println("  approvals approve|deny ID");
        out.println();
        out.println("Default server: http://127.0.0.1:7820; only loopback HTTP URLs are supported.");
        out.println("Place --server before the command. Persistent output is JSON; watch emits SSE.");
        out.println("Artifact content is written exactly as UTF-8 text. Cancel requests may remain pending until process cleanup.");
        out.println("Reconcile a retained workspace guard only after verifying the provider and its child tools have stopped.");
        out.println("Worker enrollment tokens are secrets: only the enrollment response prints one; store and transfer it privately.");
        out.println("Remote bindings select worker-authorized workspace aliases, never arbitrary host paths. Files are not synchronized.");
        out.println("Worker revocation prevents new work but does not prove that disconnected remote processes have stopped.");
        out.println("Review remote stopped processes with workers reconcile; expired or uncertain leases are not automatically replayed.");
        out.println("Remote human access is configured separately over HTTPS; pairing codes grant only the named projects and role.");
        out.println("A viewer can inspect; an operator can approve or cancel supported independent tasks. Engineering controls require local access.");
        out.println("Engineering profiles fix commands and targets; every step requires approval. Passing checks still requires human review.");
        out.println("Git, CI and deployment use separate operations. A receipt confirms acceptance, not remote CI or deployment success.");
        out.println("Engineering operations cannot be retried or resumed. Unknown effects require process and target review before reconciliation.");
        out.println("The Worker host also retains local ownership: inspect and reconcile its lease there before restarting.");
        out.println("Pause stops native work at its next committed checkpoint; a pending approval still needs a decision.");
        out.println("Context inspection requires a workspace grant and reads local metadata; MCP discovery starts only during approved execution.");
        out.println("Resume creates a linked continuation with retained budgets; retry starts fresh and may repeat earlier effects.");
        out.println("Reuse the same --idempotency-key and unchanged input when a run submission response is uncertain.");
        out.println("The local demo and stub scenarios are fixtures; external provider availability is reported by the server.");
    }

}
