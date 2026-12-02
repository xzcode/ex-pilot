package io.execvori.control.engineering;

import io.execvori.control.WorkflowGitEvidence;
import io.execvori.runtime.spi.CancellationToken;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Read-only source observations and narrowly scoped Git mutation argv; never edits operator Git policy. */
final class EngineeringGit {
    record Source(String workspace, String identity, String head, String branch, String indexSha256, String sha256) { }

    static Source source(Path workspace, String executable) {
        Path root = canonical(workspace);
        String head = text(root, executable, "rev-parse", "--verify", "HEAD").strip();
        if (!head.matches("[a-f0-9]{40}|[a-f0-9]{64}")) throw invalid("An exact local Git HEAD is required");
        WorkflowGitEvidence.Snapshot snapshot = WorkflowGitEvidence.snapshot(root, head);
        String index = text(root, executable, "ls-files", "--stage", "-z");
        String identity = identity(root) + "\n" + snapshot.identity();
        // Ignored generated outputs are intentionally not source inputs. Untracked non-ignored files are.
        StringBuilder source = new StringBuilder(identity).append('\n').append(snapshot.commonDirectory())
                .append('\n').append(snapshot.gitDirectory()).append('\n').append(head).append('\n').append(snapshot.branch())
                .append('\n').append(EngineeringCatalog.sha256(index));
        for (var change : snapshot.changes()) source.append('\n').append(change.path().length()).append(':')
                .append(change.path()).append(':').append(change.kind()).append(':').append(change.bytes())
                .append(':').append(change.sha256()).append(':').append(change.mode());
        if (!head.equals(text(root, executable, "rev-parse", "--verify", "HEAD").strip())
                || !index.equals(text(root, executable, "ls-files", "--stage", "-z")))
            throw invalid("Git source changed while its engineering plan was prepared");
        return new Source(root.toString(), identity, head, snapshot.branch(), EngineeringCatalog.sha256(index),
                EngineeringCatalog.sha256(source.toString()));
    }

    static void validateMutation(Path workspace, String executable, EngineeringProtocol.Kind kind) {
        requireSourceMatchesAction(workspace, executable, kind);
        if (kind == EngineeringProtocol.Kind.GIT_COMMIT && text(workspace, executable, "diff", "--cached", "--name-only", "-z",
                "--no-ext-diff", "--no-textconv", "--").isEmpty())
            throw invalid("A Git commit requires an explicitly staged change; engineering never stages files automatically");
        // Refuse active hooks instead of disabling a potentially mandatory operator policy.
        String hooksPath = optional(workspace, executable, "config", "--path", "--get", "core.hooksPath");
        if (hooksPath == null) hooksPath = text(workspace, executable, "rev-parse", "--path-format=absolute", "--git-path", "hooks").strip();
        Path hooks = Path.of(hooksPath); if (!hooks.isAbsolute()) hooks = workspace.resolve(hooks);
        if (Files.isDirectory(hooks)) {
            try (var files = Files.list(hooks)) {
                if (files.anyMatch(path -> !path.getFileName().toString().endsWith(".sample")
                        && !Files.isDirectory(path) && Files.isExecutable(path)))
                    throw invalid("Active Git hooks require the operator's Git client; engineering actions will not bypass them");
            } catch (IOException failed) { throw invalid("Effective Git hooks cannot be inspected"); }
        } else if (!Files.notExists(hooks) && !Files.exists(hooks)) throw invalid("Effective Git hooks cannot be inspected");
        String signing = optional(workspace, executable, "config", "--get", kind == EngineeringProtocol.Kind.GIT_COMMIT ? "commit.gpgsign" : "push.gpgsign");
        if (signing != null && !List.of("false", "no", "off", "0").contains(signing.strip().toLowerCase(java.util.Locale.ROOT)))
            throw invalid("Configured Git signing requires the operator's Git client; its policy is preserved");
        if (kind == EngineeringProtocol.Kind.GIT_PUSH) {
            if (optional(workspace, executable, "config", "--get-regexp", "^http\\..*\\.followredirects$") != null)
                throw invalid("URL-specific Git redirect policies require the operator's Git client; the reviewed push target cannot change");
            if (optional(workspace, executable, "config", "--get-regexp", "^url\\..*\\.(insteadof|pushinsteadof)$") != null)
                throw invalid("Configured Git URL rewrites prevent an exact reviewed push destination");
            if (optional(workspace, executable, "config", "--get-regexp", "^remote\\..*\\.pushoption$") != null
                    || optional(workspace, executable, "config", "--get-all", "push.pushOption") != null)
                throw invalid("Configured Git push options require the operator's Git client");
        }
    }

    static void requireSourceMatchesAction(Path workspace, String executable, EngineeringProtocol.Kind kind) {
        if (kind == EngineeringProtocol.Kind.PIPELINE) return;
        if (kind == EngineeringProtocol.Kind.GIT_COMMIT) {
            String unstaged = text(workspace, executable, "diff", "--name-only", "-z", "--no-ext-diff", "--no-textconv", "--");
            String untracked = text(workspace, executable, "ls-files", "--others", "--exclude-standard", "-z");
            if (!unstaged.isEmpty() || !untracked.isEmpty())
                throw invalid("Git commit requires the working tree to match the reviewed index and contain no non-ignored untracked files; stage the intended source explicitly and run the pipeline again");
        } else if (!text(workspace, executable, "status", "--porcelain=v1", "-z", "--untracked-files=all").isEmpty()) {
            throw invalid("This integration requires a clean reviewed source commit: staged, unstaged and non-ignored untracked changes are not allowed; ignored generated outputs may remain");
        }
    }

    static List<String> commitArgv(String executable, String message) {
        return List.of(executable, "commit", "-m", message);
    }

    static List<String> pushArgv(String executable, String remote, String head, String targetRef) {
        return List.of(executable, "-c", "push.followTags=false", "-c", "http.followRedirects=false", "push", "--porcelain", "--verify",
                "--recurse-submodules=no", "--", remote, head + ":" + targetRef);
    }

    static String verifyCommit(Path workspace, String executable, String previousHead, String expectedIndexSha256) {
        String head = text(workspace, executable, "rev-parse", "--verify", "HEAD").strip();
        String parents = text(workspace, executable, "rev-list", "--parents", "-n", "1", head).strip();
        if (head.equals(previousHead) || !parents.equals(head + " " + previousHead))
            throw invalid("Git commit did not produce exactly one child of the reviewed HEAD");
        String tree = text(workspace, executable, "ls-tree", "-r", "-z", head);
        StringBuilder index = new StringBuilder();
        if (!tree.isEmpty()) for (String entry : tree.substring(0, tree.length() - 1).split("\u0000", -1)) {
            int tab = entry.indexOf('\t'); if (tab < 1) throw invalid("Git commit returned an invalid tree");
            String[] attributes = entry.substring(0, tab).split(" ");
            if (attributes.length != 3 || !attributes[1].equals("blob")) throw invalid("Git commit returned an unsupported tree entry");
            index.append(attributes[0]).append(' ').append(attributes[2]).append(" 0\t").append(entry.substring(tab + 1)).append('\0');
        }
        if (!EngineeringCatalog.sha256(index.toString()).equals(expectedIndexSha256))
            throw invalid("Git commit tree does not match the exact reviewed index");
        return head;
    }

    static Map<String, String> environment() {
        // Keep the operator's Git configuration, trust, signing and credential-helper files available.
        // Provider API variables are not copied to Git. Repository-redirection variables are omitted.
        Map<String, String> result = new TreeMap<>();
        for (String name : List.of("PATH", "HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "XDG_CONFIG_HOME",
                "SystemRoot", "SYSTEMROOT", "WINDIR", "TMP", "TEMP", "LANG", "LC_ALL", "SSH_AUTH_SOCK",
                "GIT_SSH", "GIT_SSH_COMMAND", "GIT_SSH_VARIANT", "GIT_ASKPASS", "SSH_ASKPASS")) {
            String value = System.getenv(name); if (value != null) result.put(name, value);
        }
        System.getenv().forEach((name, value) -> { if (name.startsWith("GIT_CONFIG_")) result.put(name, value); });
        result.put("GIT_TERMINAL_PROMPT", "0"); result.put("GIT_NO_LAZY_FETCH", "1");
        result.put("GIT_OPTIONAL_LOCKS", "0");
        return result;
    }

    static String text(Path workspace, String executable, String... arguments) {
        EngineeringProcessRunner.Result result = read(workspace, executable, arguments);
        if (result.exitCode() != 0 || result.truncated()) throw invalid("Git refused a bounded engineering source inspection");
        return result.output();
    }

    private static String optional(Path workspace, String executable, String... arguments) {
        EngineeringProcessRunner.Result result = read(workspace, executable, arguments);
        if (result.exitCode() == 1 && !result.truncated()) return null;
        if (result.exitCode() != 0 || result.truncated()) throw invalid("Effective Git policy could not be inspected");
        return result.output().stripTrailing();
    }

    private static EngineeringProcessRunner.Result read(Path workspace, String executable, String... arguments) {
        List<String> argv = new ArrayList<>(List.of(executable, "--no-optional-locks", "-c", "core.fsmonitor=false",
                "-c", "submodule.recurse=false", "-C", workspace.toString()));
        argv.addAll(List.of(arguments));
        return EngineeringProcessRunner.run(argv, workspace, environment(), Duration.ofSeconds(10), 4 * 1024 * 1024,
                CancellationToken.NONE, pid -> { });
    }

    static Path canonical(Path workspace) {
        try {
            Path root = workspace.toRealPath();
            if (root.getParent() == null || !Files.isDirectory(root) || !Files.exists(root.resolve(".git")))
                throw invalid("Engineering execution requires an existing authorized Git checkout root");
            return root;
        } catch (IOException failed) { throw invalid("Engineering workspace is unavailable"); }
    }

    private static String identity(Path root) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return root + ":" + attributes.fileKey() + ":" + attributes.creationTime();
        } catch (IOException failed) { throw invalid("Engineering workspace identity cannot be read"); }
    }

    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
}
