package io.execvori.control.engineering;

import static io.execvori.control.engineering.EngineeringProtocol.*;
import io.execvori.domain.Project;
import io.execvori.domain.RunState;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Operator-only immutable profiles. Snapshots contain fixed targets and hashes, never environment values. */
public final class EngineeringCatalog {
    public record Command(String stage, List<String> argv, Set<String> environment, long timeoutSeconds, int maxOutputBytes) {
        public Command {
            if (!List.of("BUILD", "TEST", "REVIEW").contains(stage)) throw invalid("Engineering stage must be BUILD, TEST or REVIEW");
            argv = fixedArgv(argv); environment = environment == null ? Set.of() : Set.copyOf(environment);
            if (environment.size() > 32 || environment.stream().anyMatch(name -> !name.matches("[A-Za-z_][A-Za-z0-9_]{0,127}")))
                throw invalid("Engineering environment entries must be bounded variable names");
            budget(timeoutSeconds, maxOutputBytes);
        }
    }

    public record Git(String executable, String message, String remote, String targetRef, boolean allowLocalRemoteTest,
                      long timeoutSeconds, int maxOutputBytes) {
        public Git {
            absoluteExecutable(executable); message = message == null ? "" : message;
            remote = remote == null ? "" : remote; targetRef = targetRef == null ? "" : targetRef;
            if (message.length() > 4096 || message.indexOf('\0') >= 0) throw invalid("Git commit message is too large or invalid");
            if (!remote.isEmpty()) EngineeringCatalog.remote(remote, allowLocalRemoteTest);
            if (!targetRef.isEmpty() && (!targetRef.matches("refs/heads/[A-Za-z0-9][A-Za-z0-9._/-]{0,190}")
                    || targetRef.contains("..") || targetRef.contains("//") || targetRef.endsWith("/") || targetRef.endsWith(".")
                    || targetRef.endsWith(".lock") || targetRef.contains("/."))) throw invalid("Git push requires one ordinary exact branch ref");
            budget(timeoutSeconds, maxOutputBytes);
        }
    }

    public record Http(URI endpoint, String body, String tokenEnvironment, boolean allowLoopbackHttpTest,
                       long timeoutSeconds, int maxResponseBytes) {
        public Http {
            Objects.requireNonNull(endpoint, "endpoint");
            boolean fixture = allowLoopbackHttpTest && "http".equals(endpoint.getScheme()) && loopback(endpoint.getHost());
            if ((!"https".equals(endpoint.getScheme()) && !fixture) || endpoint.getHost() == null
                    || endpoint.getRawUserInfo() != null || endpoint.getRawQuery() != null || endpoint.getRawFragment() != null
                    || endpoint.getPort() == 0 || endpoint.getPort() > 65535 || endpoint.toASCIIString().length() > 2048
                    || endpoint.getPath() == null || endpoint.getPath().isEmpty())
                throw invalid("Engineering HTTP requires fixed HTTPS, or explicit numeric-loopback test HTTP, without credentials/query/fragment");
            if (body == null || body.getBytes(StandardCharsets.UTF_8).length > 65536
                    || !body.contains("${sourceCommit}") || !body.contains("${evidenceSha256}")
                    || body.replace("${sourceCommit}", "").replace("${evidenceSha256}", "").contains("${"))
                throw invalid("HTTP body must bind ${sourceCommit} and ${evidenceSha256}, with no other template variables");
            tokenEnvironment = tokenEnvironment == null ? "" : tokenEnvironment;
            if ((!tokenEnvironment.isEmpty() && !tokenEnvironment.matches("[A-Za-z_][A-Za-z0-9_]{0,127}"))
                    || (tokenEnvironment.isEmpty() && !fixture))
                throw invalid("A non-fixture engineering HTTP profile requires a dedicated token environment variable name");
            budget(timeoutSeconds, maxResponseBytes);
        }
    }

    public record Profile(String name, Kind kind, List<Command> steps, Git git, Http http) {
        public Profile {
            text(name, "profile name", 256); Objects.requireNonNull(kind, "kind");
            steps = steps == null ? List.of() : List.copyOf(steps);
            switch (kind) {
                case PIPELINE -> {
                    if (git != null || http != null || !steps.stream().map(Command::stage).toList().equals(List.of("BUILD", "TEST", "REVIEW")))
                        throw invalid("A pipeline contains fixed BUILD, TEST and REVIEW steps in that order");
                    if (steps.stream().mapToLong(Command::maxOutputBytes).sum() > 1500000)
                        throw invalid("The combined pipeline output budget must fit its 1.5 MiB retained evidence budget");
                }
                case GIT_COMMIT -> {
                    if (!steps.isEmpty() || git == null || http != null || git.message().isBlank() || !git.remote().isEmpty() || !git.targetRef().isEmpty())
                        throw invalid("A Git commit profile requires only its executable, exact message and budgets");
                }
                case GIT_PUSH -> {
                    if (!steps.isEmpty() || git == null || http != null || git.remote().isEmpty() || git.targetRef().isEmpty() || !git.message().isEmpty())
                        throw invalid("A Git push profile requires only its executable, fixed remote, branch ref and budgets");
                }
                case CI, DEPLOY -> {
                    if (!steps.isEmpty() || git != null || http == null) throw invalid("CI and deployment profiles require one fixed HTTP action");
                }
            }
        }
    }

    public record ProfileView(String id, String name, Kind kind, List<String> stages) {
        public ProfileView { stages = List.copyOf(stages); }
    }

    record Executable(String path, String realPath, String sha256) { }
    record Plan(String workspaceIdentity, String branch, String indexSha256, Executable git,
                List<Executable> commands, String sourceEvidenceSha256, String expandedBody) {
        Plan { commands = List.copyOf(commands); }
    }

    private final boolean enabled;
    private final Map<String, Profile> configured;

    public EngineeringCatalog(boolean enabled, Map<String, Profile> profiles) {
        this.enabled = enabled; var copy = new TreeMap<String, Profile>();
        if (profiles != null) profiles.forEach((id, profile) -> { profileId(id); copy.put(id, Objects.requireNonNull(profile)); });
        if (copy.size() > 32) throw invalid("At most 32 engineering profiles can be configured");
        configured = Map.copyOf(copy);
    }

    public boolean enabled() { return enabled; }
    public List<ProfileView> profiles() {
        if (!enabled) return List.of();
        return new TreeMap<>(configured).entrySet().stream().map(entry -> new ProfileView(entry.getKey(), entry.getValue().name(),
                entry.getValue().kind(), entry.getValue().kind() == Kind.PIPELINE
                ? entry.getValue().steps().stream().map(Command::stage).toList() : List.of(entry.getValue().kind().name()))).toList();
    }

    public PlanSnapshot snapshot(Project project, String profileId, Execution source) {
        Profile profile = profile(profileId);
        Path workspace = EngineeringGit.canonical(project.workspace());
        if (profile.kind() == Kind.PIPELINE) {
            if (source != null) throw invalid("A pipeline does not consume an integration source");
        } else {
            if (source == null || !project.id().equals(source.projectId()) || !workspace.toString().equals(source.snapshot().workspace()))
                throw invalid("An integration action requires a reviewed pipeline in the same project and checkout");
            validateReviewedSource(source);
        }
        Executable git = executable(profile.git() == null ? findGit() : profile.git().executable());
        EngineeringGit.Source observed = EngineeringGit.source(workspace, git.path());
        if (source != null && !observed.sha256().equals(source.resultSourceSha256())) throw invalid("The reviewed pipeline source changed");
        if (profile.kind() == Kind.GIT_COMMIT || profile.kind() == Kind.GIT_PUSH) {
            EngineeringGit.validateMutation(workspace, git.path(), profile.kind());
            if (!observed.branch().startsWith("refs/heads/")) throw invalid("Git mutations require an attached, explicitly reviewed local branch");
        } else EngineeringGit.requireSourceMatchesAction(workspace, git.path(), profile.kind());
        List<Executable> commands = profile.steps().stream().map(step -> executable(step.argv().getFirst())).toList();
        String sourceEvidence = source == null ? "" : source.evidenceSha256();
        String expanded = profile.http() == null ? "" : profile.http().body().replace("${sourceCommit}", observed.head())
                .replace("${evidenceSha256}", sourceEvidence);
        Plan plan = new Plan(observed.identity(), observed.branch(), observed.indexSha256(), git, commands, sourceEvidence, expanded);
        return new PlanSnapshot(profileId, profile.kind(), workspace.toString(), configurationSha256(profile), observed.head(),
                observed.sha256(), encode(plan));
    }

    public void validate(PlanSnapshot snapshot) {
        Profile profile = profile(snapshot.profileId()); Plan plan = decode(snapshot.plan());
        if (profile.kind() != snapshot.kind() || !configurationSha256(profile).equals(snapshot.configurationSha256()))
            throw invalid("The engineering profile changed after this plan was prepared");
        requireExecutable(plan.git());
        if (plan.commands().size() != profile.steps().size()) throw invalid("The saved engineering step list is invalid");
        for (int index = 0; index < plan.commands().size(); index++) {
            if (!profile.steps().get(index).argv().getFirst().equals(plan.commands().get(index).path())) throw invalid("The saved command target changed");
            requireExecutable(plan.commands().get(index));
        }
        EngineeringGit.Source current = EngineeringGit.source(Path.of(snapshot.workspace()), plan.git().path());
        if (!current.identity().equals(plan.workspaceIdentity()) || !current.head().equals(snapshot.sourceHead())
                || !current.sha256().equals(snapshot.sourceSha256()) || !current.indexSha256().equals(plan.indexSha256())
                || !current.branch().equals(plan.branch())) throw invalid("The engineering source changed; create a new plan and review its current inputs");
        if (profile.kind() == Kind.GIT_COMMIT || profile.kind() == Kind.GIT_PUSH)
            EngineeringGit.validateMutation(Path.of(snapshot.workspace()), plan.git().path(), profile.kind());
        else EngineeringGit.requireSourceMatchesAction(Path.of(snapshot.workspace()), plan.git().path(), profile.kind());
        if (profile.http() != null && !profile.http().body().replace("${sourceCommit}", snapshot.sourceHead())
                .replace("${evidenceSha256}", plan.sourceEvidenceSha256()).equals(plan.expandedBody()))
            throw invalid("The saved HTTP action no longer matches its fixed source-bound body");
    }

    public void validateReviewedSource(Execution source) {
        if (source.kind() != Kind.PIPELINE || source.runState() != RunState.SUCCEEDED || source.latestReview() == null
                || source.latestReview().decision() != ReviewDecision.ACCEPTED || source.evidenceSha256() == null
                || !source.evidenceSha256().equals(source.latestReview().evidenceSha256())
                || !source.resultSourceSha256().equals(source.latestReview().sourceSha256()))
            throw invalid("An integration source requires accepted review of its exact successful pipeline evidence");
        validateEvidenceSource(source);
    }

    public void validateEvidenceSource(Execution source) {
        if (source.runState() != RunState.SUCCEEDED || source.evidenceSha256() == null)
            throw invalid("An engineering review requires retained successful execution evidence");
        Profile profile = profile(source.profileId());
        if (!configurationSha256(profile).equals(source.snapshot().configurationSha256()))
            throw invalid("The pipeline profile changed after its evidence was captured");
        Plan plan = decode(source.snapshot().plan()); requireExecutable(plan.git());
        if (profile.steps().size() != plan.commands().size()) throw invalid("The retained pipeline step list changed");
        for (int i = 0; i < plan.commands().size(); i++) {
            if (!profile.steps().get(i).argv().getFirst().equals(plan.commands().get(i).path())) throw invalid("The pipeline executable target changed");
            requireExecutable(plan.commands().get(i));
        }
        EngineeringGit.Source current = EngineeringGit.source(Path.of(source.snapshot().workspace()), plan.git().path());
        if (!current.sha256().equals(source.resultSourceSha256())) throw invalid("The accepted source changed after pipeline review");
    }

    Profile profile(String id) {
        if (!enabled) throw invalid("Engineering automation is disabled by the operator");
        Profile profile = configured.get(id); if (profile == null) throw invalid("The requested engineering profile is not configured");
        return profile;
    }

    static Map<String, String> commandEnvironment(Set<String> names) {
        Map<String, String> result = new TreeMap<>();
        for (String name : List.of("PATH", "SystemRoot", "SYSTEMROOT", "WINDIR", "TMP", "TEMP", "LANG", "LC_ALL")) {
            String value = System.getenv(name); if (value != null) result.put(name, value);
        }
        for (String name : names) {
            String value = System.getenv(name);
            if (value == null) throw invalid("A configured engineering environment variable is unavailable");
            result.put(name, value);
        }
        return result;
    }

    static Executable executable(String value) {
        absoluteExecutable(value);
        try {
            Path path = Path.of(value), real = path.toRealPath();
            if (!Files.isRegularFile(real) || !Files.isExecutable(real) || Files.size(real) > 256L * 1024 * 1024)
                throw invalid("The configured executable is unavailable or exceeds its hashing budget");
            MessageDigest digest = digest();
            try (var input = Files.newInputStream(real)) {
                byte[] buffer = new byte[8192]; long size = 0; int read;
                while ((read = input.read(buffer)) != -1) {
                    if ((size += read) > 256L * 1024 * 1024) throw invalid("The executable exceeds its hashing budget");
                    digest.update(buffer, 0, read);
                }
            }
            return new Executable(value, real.toString(), HexFormat.of().formatHex(digest.digest()));
        } catch (IOException failure) { throw invalid("The configured executable cannot be inspected"); }
    }

    static void requireExecutable(Executable expected) {
        if (!expected.equals(executable(expected.path()))) throw invalid("The reviewed executable changed; no action was started");
    }

    static String sha256(String value) { return sha256(value.getBytes(StandardCharsets.UTF_8)); }
    static String sha256(byte[] value) { return HexFormat.of().formatHex(digest().digest(value)); }
    static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static String configurationSha256(Profile profile) {
        return sha256(binary(output -> {
            output.writeInt(1); output.writeUTF(profile.name()); output.writeUTF(profile.kind().name());
            output.writeInt(profile.steps().size());
            for (Command step : profile.steps()) {
                output.writeUTF(step.stage()); output.writeInt(step.argv().size()); for (String value : step.argv()) output.writeUTF(value);
                output.writeInt(step.environment().size()); for (String value : new TreeSet<>(step.environment())) output.writeUTF(value);
                output.writeLong(step.timeoutSeconds()); output.writeInt(step.maxOutputBytes());
            }
            if (profile.git() != null) {
                Git git = profile.git(); output.writeUTF(git.executable()); output.writeUTF(git.message()); output.writeUTF(git.remote());
                output.writeUTF(git.targetRef()); output.writeBoolean(git.allowLocalRemoteTest()); output.writeLong(git.timeoutSeconds()); output.writeInt(git.maxOutputBytes());
            }
            if (profile.http() != null) {
                Http http = profile.http(); output.writeUTF(http.endpoint().toASCIIString()); write(output, http.body());
                output.writeUTF(http.tokenEnvironment()); output.writeBoolean(http.allowLoopbackHttpTest());
                output.writeLong(http.timeoutSeconds()); output.writeInt(http.maxResponseBytes());
            }
        }));
    }

    private static String encode(Plan plan) {
        return Base64.getEncoder().encodeToString(binary(output -> {
            output.writeInt(1); output.writeUTF(plan.workspaceIdentity()); output.writeUTF(plan.branch()); output.writeUTF(plan.indexSha256());
            writeExecutable(output, plan.git()); output.writeInt(plan.commands().size());
            for (Executable executable : plan.commands()) writeExecutable(output, executable);
            output.writeUTF(plan.sourceEvidenceSha256()); write(output, plan.expandedBody());
        }));
    }

    static Plan decode(String value) {
        try {
            if (value.length() > MAX_PLAN_BYTES) throw invalid("Engineering plan exceeds its byte budget");
            byte[] bytes = Base64.getDecoder().decode(value);
            try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes))) {
                if (input.readInt() != 1) throw invalid("Unsupported engineering plan version");
                String identity = input.readUTF(), branch = input.readUTF(), index = input.readUTF();
                Executable git = readExecutable(input); int count = input.readInt();
                if (count < 0 || count > 3) throw invalid("Invalid engineering plan command count");
                List<Executable> commands = new ArrayList<>(); for (int i = 0; i < count; i++) commands.add(readExecutable(input));
                String evidence = input.readUTF(); String body = read(input); if (input.available() != 0) throw invalid("Trailing engineering plan content");
                EngineeringProtocol.sha256(index); if (!evidence.isEmpty()) EngineeringProtocol.sha256(evidence);
                return new Plan(identity, branch, index, git, commands, evidence, body);
            }
        } catch (IOException | IllegalArgumentException invalid) { throw invalid("The persisted engineering plan is invalid"); }
    }

    private static void writeExecutable(DataOutputStream output, Executable executable) throws IOException {
        output.writeUTF(executable.path()); output.writeUTF(executable.realPath()); output.writeUTF(executable.sha256());
    }
    private static Executable readExecutable(DataInputStream input) throws IOException {
        String path = input.readUTF(), real = input.readUTF(), hash = input.readUTF(); absoluteExecutable(path); absoluteExecutable(real); EngineeringProtocol.sha256(hash);
        return new Executable(path, real, hash);
    }
    private static void write(DataOutputStream output, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8); output.writeInt(bytes.length); output.write(bytes);
    }
    private static String read(DataInputStream input) throws IOException {
        int length = input.readInt(); if (length < 0 || length > 131072) throw invalid("Invalid engineering body size");
        byte[] bytes = input.readNBytes(length); if (bytes.length != length) throw invalid("Incomplete engineering body");
        return new String(bytes, StandardCharsets.UTF_8);
    }
    private interface Encoder { void write(DataOutputStream output) throws IOException; }
    private static byte[] binary(Encoder encoder) {
        try { var bytes = new ByteArrayOutputStream(); try (var output = new DataOutputStream(bytes)) { encoder.write(output); } return bytes.toByteArray(); }
        catch (IOException impossible) { throw invalid("Engineering configuration exceeds its canonical encoding budget"); }
    }

    private static List<String> fixedArgv(List<String> arguments) {
        if (arguments == null || arguments.isEmpty() || arguments.size() > 32) throw invalid("Engineering commands require bounded fixed argv");
        List<String> argv = List.copyOf(arguments); absoluteExecutable(argv.getFirst()); long bytes = 0;
        for (String value : argv) {
            if (value.length() > 8192 || value.chars().anyMatch(Character::isISOControl)) throw invalid("Engineering command arguments must be bounded printable values");
            bytes += value.getBytes(StandardCharsets.UTF_8).length;
        }
        if (bytes > 16384) throw invalid("Engineering argv exceeds 16 KiB"); return argv;
    }
    private static void absoluteExecutable(String value) {
        if (value == null || value.isBlank() || value.length() > 8192 || value.chars().anyMatch(Character::isISOControl)
                || !Path.of(value).isAbsolute()) throw invalid("Engineering commands require an absolute executable path");
    }
    private static void budget(long seconds, int bytes) {
        if (seconds < 1 || seconds > 3600 || bytes < 1024 || bytes > 1048576) throw invalid("Engineering action budgets must be 1..3600 seconds and 1 KiB..1 MiB");
    }
    private static boolean loopback(String host) { return "127.0.0.1".equals(host) || "[::1]".equals(host) || "::1".equals(host); }
    private static void remote(String value, boolean localFixture) {
        if (value.length() > 2048 || value.chars().anyMatch(Character::isISOControl)) throw invalid("Invalid fixed Git remote");
        if (localFixture && Path.of(value).isAbsolute()) return;
        URI remote;
        try { remote = URI.create(value); } catch (IllegalArgumentException invalid) { throw invalid("Git push requires a fixed HTTPS or SSH URL"); }
        if (!List.of("https", "ssh").contains(remote.getScheme()) || remote.getHost() == null || remote.getRawQuery() != null
                || remote.getRawFragment() != null || remote.getRawUserInfo() != null || remote.getPath() == null || remote.getPath().isBlank())
            throw invalid("Git push requires a fixed HTTPS or SSH URL without embedded credentials, or explicit local test remote");
    }
    private static String findGit() {
        String executable = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win") ? "git.exe" : "git";
        String path = System.getenv("PATH"); if (path != null) for (String directory : path.split(java.util.regex.Pattern.quote(java.io.File.pathSeparator))) {
            if (directory.isBlank()) continue;
            Path candidate = Path.of(directory).resolve(executable).toAbsolutePath().normalize();
            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) return candidate.toString();
        }
        throw invalid("An accessible Git executable is required for engineering source evidence");
    }
    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
}
