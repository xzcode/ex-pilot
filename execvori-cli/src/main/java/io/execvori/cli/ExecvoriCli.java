package io.execvori.cli;

import io.execvori.control.DemoService;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.EventPayload;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.stream.Collectors;

/** Framework-free CLI for exercising the same runtime facade as the local server. */
public final class ExecvoriCli {
    public static final String VERSION = implementationVersion();
    private static final String DEFAULT_PROMPT = "Verify the Execvori EX M0 runtime contract.";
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
                    out.println("Execvori EX " + VERSION + " (M0)");
                }
                case "runtimes" -> {
                    requireSingleArgument(args);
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
                    out.println("Execvori EX " + VERSION + " (M0)");
                    out.println("Java: " + Runtime.version());
                    out.println("Storage: IN_MEMORY (not persisted)");
                    out.println("Available runtimes: " + demos.runtimes().stream().map(r -> r.id())
                            .collect(Collectors.joining(", ")));
                    out.println("External providers: not implemented; no model credentials required.");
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
        out.println("Execvori EX " + VERSION + " — local M0 command line");
        out.println("Usage: java -jar execvori-cli-" + VERSION + ".jar <command>");
        out.println();
        out.println("Commands:");
        out.println("  help, --help                 Show this help");
        out.println("  version, --version           Show version");
        out.println("  runtimes                     List available runtime capabilities");
        out.println("  demo [--prompt <text>]        Run the deterministic in-memory stub");
        out.println("  doctor                       Show local runtime prerequisites");
        out.println();
        out.println("M0 does not call models, execute commands, or save sessions.");
    }

    private static String implementationVersion() {
        String version = ExecvoriCli.class.getPackage().getImplementationVersion();
        return version == null ? "0.1.0-SNAPSHOT" : version;
    }
}
