package io.execvori.server;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.execvori.control.ExecutionService;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.control.workbench.ProfileRuntime;
import io.execvori.runtime.codex.CodexOptions;
import io.execvori.runtime.codex.CodexRuntime;
import io.execvori.runtime.external.ClaudeCodeRuntime;
import io.execvori.runtime.external.ExternalOptions;
import io.execvori.runtime.external.OpenCodeRuntime;
import io.execvori.runtime.nativeapi.NativeOptions;
import io.execvori.runtime.nativeapi.NativeRuntime;
import io.execvori.runtime.spi.AgentRuntime;
import io.execvori.runtime.spi.RuntimeAvailability;
import io.execvori.runtime.spi.RuntimeContextView;
import io.execvori.runtime.spi.RuntimeDescriptor;
import io.execvori.runtime.spi.RuntimeSession;
import io.execvori.runtime.spi.SessionRequest;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import static io.execvori.server.WorkbenchConfiguration.*;

/** Local operator configuration. Tasks, remote devices and repository files cannot modify it. */
final class WorkbenchService implements AutoCloseable {
    private static final Set<String> KINDS = Set.of("native-api", "codex", "claude-code", "opencode");
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32)
                    .maxStringLength(65536).maxNumberLength(32).build()).build())
            .findAndRegisterModules().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private final WorkbenchFiles files;
    private State state;
    private ExecutionService executions;

    WorkbenchService(Path directory) {
        this(directory, null);
    }

    WorkbenchService(Path directory, WorkbenchFiles.Publisher publisher) {
        files = publisher == null ? new WorkbenchFiles(directory, encode(State.empty()))
                : new WorkbenchFiles(directory, encode(State.empty()), publisher);
        try {
            state = JSON.readValue(files.read(), State.class);
            validateState(state);
        } catch (IOException | RuntimeException invalid) {
            files.close();
            throw new StoreException("Workbench configuration is incompatible or corrupt; preserve the encrypted files for inspection.", invalid);
        }
    }

    synchronized List<ProfileRuntime> runtimes() { return runtimes(state); }
    Path directory() { return files.directory(); }

    synchronized void attach(ExecutionService service) {
        if (executions != null) throw new IllegalStateException("Workbench executions already attached");
        executions = Objects.requireNonNull(service);
    }

    synchronized Snapshot snapshot() {
        // A changed/corrupt local file must not be hidden by the in-memory settings view.
        files.verify();
        return new Snapshot(state.revision(), state.providers().values().stream().map(ProviderView::of)
                .sorted(Comparator.comparing(ProviderView::name).thenComparing(ProviderView::id)).toList(),
                state.models().values().stream().sorted(Comparator.comparing(Model::name).thenComparing(Model::id)).toList(),
                state.templates().values().stream().sorted(Comparator.comparing(Template::name).thenComparing(Template::id)).toList(),
                state.profiles().values().stream().map(ProfileView::of)
                        .sorted(Comparator.comparing(ProfileView::name).thenComparing(ProfileView::runtimeId)).toList(), discovery());
    }

    synchronized Snapshot saveProvider(ProviderInput input) {
        expected(input.expectedRevision());
        Provider old = input.id() == null ? null : provider(input.id());
        if (old != null && !old.kind().equals(input.kind())) throw new IllegalArgumentException("A provider's protocol kind cannot be changed; create another provider");
        if (input.apiKey() != null && !input.apiKey().isEmpty() && input.clearApiKey()) {
            throw new IllegalArgumentException("Choose either a new credential or credential removal");
        }
        Instant now = Instant.now();
        String credential = input.clearApiKey() ? "" : input.apiKey() != null && !input.apiKey().isEmpty()
                ? input.apiKey() : old == null ? "" : old.apiKey();
        Provider saved = new Provider(old == null ? UUID.randomUUID() : old.id(), old == null ? 1 : old.revision() + 1,
                input.name().strip(), input.kind(), input.enabled(), input.endpoint(), input.apiKeyEnvironment(), credential,
                input.allowLoopbackHttp(), input.executable(), input.arguments(), input.startupTimeoutSeconds(),
                input.runTimeoutSeconds(), old == null ? now : old.createdAt(), now);
        validateProvider(saved);
        Map<UUID, Provider> providers = new LinkedHashMap<>(state.providers());
        Map<UUID, Model> models = new LinkedHashMap<>(state.models());
        Map<UUID, Template> templates = new LinkedHashMap<>(state.templates());
        Map<String, Profile> profiles = new LinkedHashMap<>(state.profiles());
        providers.put(saved.id(), saved);
        retire(profiles, p -> p.provider().id().equals(saved.id()), !saved.enabled());
        for (Model model : List.copyOf(models.values())) if (model.providerId().equals(saved.id())) {
            Model renewed = renewed(model, now);
            models.put(renewed.id(), renewed);
            addProfile(profiles, saved, renewed, null);
            renewTemplates(templates, profiles, saved, renewed, now);
        }
        return commit(providers, models, templates, profiles);
    }

    // One catalog transaction: quick setup cannot leave a provider without its
    // initial model or silently create duplicates after a stale response.
    synchronized Snapshot quickAgent(long expectedRevision, String preset, String modelIdentifier, String apiKey,
                                     String customEndpoint, String customName) {
        return quickAgent(expectedRevision, preset, modelIdentifier, apiKey, customEndpoint, customName, "");
    }

    synchronized Snapshot quickAgent(long expectedRevision, String preset, String modelIdentifier, String apiKey,
                                     String customEndpoint, String customName, String selectedExecutable) {
        expected(expectedRevision);
        final boolean cli = Set.of("codex", "claude-code", "opencode").contains(preset);
        String kind = cli ? preset : "native-api";
        String name;
        String endpoint = "", environment = "", executable = "", credential = "";
        if (cli) {
            if (!modelIdentifier.isEmpty() || apiKey != null || !customEndpoint.isEmpty() || !customName.isEmpty()) {
                throw new IllegalArgumentException("Detected CLI setup does not accept overrides or API credentials");
            }
            name = switch (preset) {
                case "codex" -> "Codex";
                case "claude-code" -> "Claude Code";
                default -> "OpenCode";
            };
            executable = selectedExecutable.isEmpty()
                    ? findExecutable(preset.equals("claude-code") ? "claude" : preset)
                    : checkedExecutable(selectedExecutable);
            if (executable == null) throw new IllegalArgumentException("This CLI was not detected. Select its installed executable or use advanced setup.");
            if (state.providers().values().stream().anyMatch(p -> p.kind().equals(kind))) {
                throw new StoreConflictException("This CLI is already configured; select its existing model or edit its provider.");
            }
        } else {
            if (!selectedExecutable.isEmpty()) throw new IllegalArgumentException("API setup does not accept an executable");
            switch (preset) {
                case "openai" -> { name = "OpenAI"; endpoint = "https://api.openai.com/v1/chat/completions"; environment = "OPENAI_API_KEY"; }
                case "deepseek" -> { name = "DeepSeek"; endpoint = "https://api.deepseek.com/chat/completions"; environment = "DEEPSEEK_API_KEY"; }
                case "custom" -> { name = customName.strip(); endpoint = customEndpoint.strip(); environment = ""; }
                default -> throw new IllegalArgumentException("Unsupported quick setup preset");
            }
            if (!preset.equals("custom") && (!customName.isEmpty() || !customEndpoint.isEmpty())) {
                throw new IllegalArgumentException("A fixed API preset does not accept endpoint overrides");
            }
            credential = apiKey == null ? "" : apiKey;
            if (credential.isBlank() && (environment.isEmpty() || System.getenv(environment) == null || System.getenv(environment).isBlank())) {
                throw new IllegalArgumentException("Supply an API key or configure the preset's credential environment first");
            }
        }
        Instant now = Instant.now();
        Provider provider = new Provider(UUID.randomUUID(), 1, name, kind, true, endpoint, environment,
                credential, false, executable, List.of(), 30, 300, now, now);
        validateProvider(provider);
        String identifier = modelIdentifier.strip();
        String label = cli ? name : identifier.length() <= 120 ? identifier : identifier.substring(0, 120);
        Model model = new Model(UUID.randomUUID(), 1, provider.id(), label, identifier, 8, 24,
                100000, 4096, 30, null, null, "USD", runtimeId(), now, now);
        validateModel(provider, model);
        Map<UUID, Provider> providers = new LinkedHashMap<>(state.providers());
        Map<UUID, Model> models = new LinkedHashMap<>(state.models());
        Map<String, Profile> profiles = new LinkedHashMap<>(state.profiles());
        providers.put(provider.id(), provider);
        models.put(model.id(), model);
        addProfile(profiles, provider, model, null);
        return commit(providers, models, state.templates(), profiles);
    }

    synchronized Snapshot deleteProvider(UUID id, long expectedRevision) {
        expected(expectedRevision);
        provider(id);
        if (state.models().values().stream().anyMatch(model -> model.providerId().equals(id))) {
            throw new StoreConflictException("Remove this provider's model catalog entries first");
        }
        Map<UUID, Provider> providers = new LinkedHashMap<>(state.providers());
        Map<String, Profile> profiles = new LinkedHashMap<>(state.profiles());
        providers.remove(id);
        retire(profiles, p -> p.provider().id().equals(id), true);
        return commit(providers, state.models(), state.templates(), profiles);
    }

    synchronized Snapshot saveModel(ModelInput input) {
        expected(input.expectedRevision());
        Provider provider = provider(input.providerId());
        Model old = input.id() == null ? null : model(input.id());
        Instant now = Instant.now();
        Model saved = new Model(old == null ? UUID.randomUUID() : old.id(), old == null ? 1 : old.revision() + 1,
                provider.id(), input.name().strip(), input.model().strip(), input.maxTurns(), input.maxToolCalls(),
                input.maxReportedTokens(), input.maxCompletionTokens(), input.requestTimeoutSeconds(),
                price(input.inputPricePerMillion()), price(input.outputPricePerMillion()), currency(input.currency()),
                runtimeId(), old == null ? now : old.createdAt(), now);
        validateModel(provider, saved);
        Map<UUID, Model> models = new LinkedHashMap<>(state.models());
        Map<UUID, Template> templates = new LinkedHashMap<>(state.templates());
        Map<String, Profile> profiles = new LinkedHashMap<>(state.profiles());
        models.put(saved.id(), saved);
        retire(profiles, p -> p.model().id().equals(saved.id()), false);
        addProfile(profiles, provider, saved, null);
        renewTemplates(templates, profiles, provider, saved, now);
        return commit(state.providers(), models, templates, profiles);
    }

    synchronized Snapshot deleteModel(UUID id, long expectedRevision) {
        expected(expectedRevision);
        model(id);
        if (state.templates().values().stream().anyMatch(template -> template.modelId().equals(id))) {
            throw new StoreConflictException("Remove templates using this model first");
        }
        Map<UUID, Model> models = new LinkedHashMap<>(state.models());
        Map<String, Profile> profiles = new LinkedHashMap<>(state.profiles());
        models.remove(id);
        retire(profiles, p -> p.model().id().equals(id), false);
        return commit(state.providers(), models, state.templates(), profiles);
    }

    synchronized Snapshot saveTemplate(TemplateInput input) {
        expected(input.expectedRevision());
        Template old = input.id() == null ? null : template(input.id());
        Model model = model(input.modelId());
        Provider provider = provider(model.providerId());
        Instant now = Instant.now();
        Template saved = new Template(old == null ? UUID.randomUUID() : old.id(), old == null ? 1 : old.revision() + 1,
                input.name().strip(), model.id(), input.instructions(), input.approvalPolicy(), runtimeId(),
                old == null ? now : old.createdAt(), now);
        validateTemplate(provider, saved);
        Map<UUID, Template> templates = new LinkedHashMap<>(state.templates());
        Map<String, Profile> profiles = new LinkedHashMap<>(state.profiles());
        templates.put(saved.id(), saved);
        retire(profiles, p -> p.template() != null && p.template().id().equals(saved.id()), false);
        addProfile(profiles, provider, model, saved);
        return commit(state.providers(), state.models(), templates, profiles);
    }

    synchronized Snapshot deleteTemplate(UUID id, long expectedRevision) {
        expected(expectedRevision);
        template(id);
        Map<UUID, Template> templates = new LinkedHashMap<>(state.templates());
        Map<String, Profile> profiles = new LinkedHashMap<>(state.profiles());
        templates.remove(id);
        retire(profiles, p -> p.template() != null && p.template().id().equals(id), false);
        return commit(state.providers(), state.models(), templates, profiles);
    }

    Probe probe(UUID id) {
        Provider configured;
        Model selected;
        synchronized (this) {
            configured = provider(id);
            selected = state.models().values().stream().filter(model -> model.providerId().equals(id)).findFirst().orElse(null);
        }
        if (!configured.enabled()) return new Probe(id, configured.kind(), false, "not-probed", "Enable this provider before an explicit availability check.", Instant.now());
        if (selected == null && configured.kind().equals("native-api")) {
            return new Probe(id, configured.kind(), false, "not-probed", "Add a model before checking this native provider's local readiness.", Instant.now());
        }
        if (selected == null) selected = new Model(UUID.randomUUID(), 1, id, configured.name(), "", 8, 24, 100000, 4096, 30,
                null, null, "USD", runtimeId(), Instant.now(), Instant.now());
        try (AgentRuntime runtime = delegate(configured, selected)) {
            var availability = runtime.availability();
            return new Probe(id, configured.kind(), availability.available(), availability.version(), availability.message(), Instant.now());
        }
    }

    private Snapshot commit(Map<UUID, Provider> providers, Map<UUID, Model> models, Map<UUID, Template> templates,
                            Map<String, Profile> profiles) {
        State next = new State(1, state.revision() + 1, providers, models, templates, profiles);
        validateState(next);
        byte[] bytes = encode(next);
        if (executions == null) throw new IllegalStateException("Workbench execution registry is not attached");
        executions.syncWorkbenchRuntimes(runtimes(next), () -> files.write(bytes));
        state = next;
        return snapshot();
    }

    private void expected(long revision) {
        if (revision < 0) throw new IllegalArgumentException("expectedRevision must be nonnegative");
        if (revision != state.revision()) throw new StoreConflictException("Workbench settings changed; reload and review before saving");
    }

    private Provider provider(UUID id) {
        Provider result = state.providers().get(id);
        if (result == null) throw new StoreNotFoundException("Workbench provider not found");
        return result;
    }
    private Model model(UUID id) {
        Model result = state.models().get(id);
        if (result == null) throw new StoreNotFoundException("Workbench model not found");
        return result;
    }
    private Template template(UUID id) {
        Template result = state.templates().get(id);
        if (result == null) throw new StoreNotFoundException("Workbench template not found");
        return result;
    }

    private static void retire(Map<String, Profile> profiles, Predicate<Profile> selected, boolean disable) {
        profiles.replaceAll((id, profile) -> selected.test(profile) ? profile.retire(disable) : profile);
    }

    private static Model renewed(Model model, Instant now) {
        return new Model(model.id(), model.revision() + 1, model.providerId(), model.name(), model.model(),
                model.maxTurns(), model.maxToolCalls(), model.maxReportedTokens(), model.maxCompletionTokens(),
                model.requestTimeoutSeconds(), model.inputPricePerMillion(), model.outputPricePerMillion(), model.currency(),
                runtimeId(), model.createdAt(), now);
    }

    private static void renewTemplates(Map<UUID, Template> templates, Map<String, Profile> profiles,
                                       Provider provider, Model model, Instant now) {
        for (Template template : List.copyOf(templates.values())) if (template.modelId().equals(model.id())) {
            Template saved = new Template(template.id(), template.revision() + 1, template.name(), template.modelId(),
                    template.instructions(), template.approvalPolicy(), runtimeId(), template.createdAt(), now);
            validateTemplate(provider, saved);
            templates.put(saved.id(), saved);
            addProfile(profiles, provider, model, saved);
        }
    }

    private static void addProfile(Map<String, Profile> profiles, Provider provider, Model model, Template template) {
        String id = template == null ? model.runtimeId() : template.runtimeId();
        Profile profile = new Profile(id, provider, model, template, true, provider.enabled(), fingerprint(id, provider, model, template));
        if (profiles.putIfAbsent(id, profile) != null) throw new IllegalArgumentException("Duplicate immutable workbench profile");
    }

    private List<ProfileRuntime> runtimes(State state) {
        List<ProfileRuntime> result = new ArrayList<>();
        try {
            for (Profile profile : state.profiles().values()) {
                ProfileView view = ProfileView.of(profile);
                var binding = new ProfileRuntime.Binding(view.runtimeId(), view.name(), view.baseRuntimeId(), view.model(),
                        ProfileRuntime.Policy.valueOf(view.approvalPolicy()), view.instructions(), view.inputPricePerMillion(),
                        view.outputPricePerMillion(), view.currency(), profile.fingerprint());
                result.add(new ProfileRuntime(binding, delegate(profile.provider(), profile.model()), profile.selectable(), profile.enabled()));
            }
            return List.copyOf(result);
        } catch (RuntimeException failure) {
            for (ProfileRuntime runtime : result) try { runtime.close(); } catch (RuntimeException ignored) { }
            throw failure;
        }
    }

    private AgentRuntime delegate(Provider provider, Model model) {
        AgentRuntime configured = rawDelegate(provider, model);
        // If an atomic publication outcome becomes uncertain, the old in-memory registry cannot
        // authorize a new attempt until restart loads the actual encrypted configuration.
        return new AgentRuntime() {
            @Override public RuntimeDescriptor descriptor() { return configured.descriptor(); }
            @Override public RuntimeAvailability availability() {
                try { files.verify(); }
                catch (StoreException invalid) { return new RuntimeAvailability(descriptor().id(), false, descriptor().version(),
                        "Local workbench settings need inspection and restart before configured execution."); }
                return configured.availability();
            }
            @Override public RuntimeSession openSession(SessionRequest request) { files.verify(); files.requireSeparateWorkspace(request.project().workspace()); return configured.openSession(request); }
            @Override public RuntimeSession resumeSession(SessionRequest request, String checkpoint) { files.verify(); files.requireSeparateWorkspace(request.project().workspace()); return configured.resumeSession(request, checkpoint); }
            @Override public void validatePrompt(SessionRequest request, String prompt) { files.verify(); files.requireSeparateWorkspace(request.project().workspace()); configured.validatePrompt(request, prompt); }
            @Override public RuntimeContextView context(SessionRequest request) { files.verify(); files.requireSeparateWorkspace(request.project().workspace()); return configured.context(request); }
            @Override public void close() { configured.close(); }
        };
    }

    private AgentRuntime rawDelegate(Provider provider, Model model) {
        if (provider.kind().equals("native-api")) {
            NativeOptions options = nativeOptions(provider, model);
            return NativeRuntime.withApiKey(options, () -> {
                files.verify();
                return !provider.apiKey().isEmpty() ? provider.apiKey()
                        : provider.apiKeyEnvironment().isEmpty() ? null : System.getenv(provider.apiKeyEnvironment());
            });
        }
        if (provider.kind().equals("codex")) return new CodexRuntime(new CodexOptions(true, provider.executable(), provider.arguments(),
                model.model().isBlank() ? null : model.model(), Duration.ofSeconds(provider.startupTimeoutSeconds()),
                Duration.ofSeconds(provider.runTimeoutSeconds()), 65536));
        ExternalOptions options = new ExternalOptions(true, provider.executable(), provider.arguments(), model.model(),
                Duration.ofSeconds(provider.startupTimeoutSeconds()), Duration.ofSeconds(provider.runTimeoutSeconds()), 65536);
        return switch (provider.kind()) {
            case "claude-code" -> new ClaudeCodeRuntime(options);
            case "opencode" -> new OpenCodeRuntime(options);
            default -> throw new IllegalArgumentException("Unsupported workbench provider protocol");
        };
    }

    private static NativeOptions nativeOptions(Provider provider, Model model) {
        String environment = !provider.apiKey().isEmpty() ? "EX_PILOT_STORED_KEY" : provider.apiKeyEnvironment();
        final URI endpoint;
        try { endpoint = URI.create(provider.endpoint()); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("The native endpoint must be a valid absolute URL"); }
        return new NativeOptions(true, endpoint, model.model(), environment, provider.allowLoopbackHttp(),
                Duration.ofSeconds(model.requestTimeoutSeconds()), Duration.ofSeconds(provider.runTimeoutSeconds()),
                model.maxTurns(), model.maxToolCalls(), model.maxReportedTokens(), model.maxCompletionTokens(),
                1048576, 2097152, 65536, 16384, Duration.ofSeconds(60), Map.of(), 262144);
    }

    private static void validateProvider(Provider provider) {
        Objects.requireNonNull(provider.id());
        if (provider.revision() < 1) throw new IllegalArgumentException("Invalid provider revision");
        printable(provider.name(), 120, false, "Provider name");
        if (!KINDS.contains(provider.kind())) throw new IllegalArgumentException("Provider kind must be native-api, codex, claude-code or opencode");
        printable(provider.apiKeyEnvironment(), 128, true, "Credential environment name");
        if (!provider.apiKeyEnvironment().isEmpty() && !provider.apiKeyEnvironment().matches("[A-Za-z_][A-Za-z0-9_]{0,127}")) {
            throw new IllegalArgumentException("Credential environment must name a variable");
        }
        if (provider.apiKey() == null || provider.apiKey().length() > 8192
                || provider.apiKey().chars().anyMatch(c -> c < 33 || c > 126)) {
            throw new IllegalArgumentException("The provider credential must be a bounded printable token");
        }
        if (provider.startupTimeoutSeconds() < 1 || provider.startupTimeoutSeconds() > 300
                || provider.runTimeoutSeconds() < 1 || provider.runTimeoutSeconds() > 86400) {
            throw new IllegalArgumentException("Provider startup/run timeouts are outside supported bounds");
        }
        if (provider.kind().equals("native-api")) {
            printable(provider.endpoint(), 2048, false, "Native endpoint");
            Model validation = new Model(UUID.randomUUID(), 1, provider.id(), "Validation", "validation", 8, 24, 100000,
                    4096, 30, null, null, "USD", runtimeId(), Instant.now(), Instant.now());
            nativeOptions(provider, validation);
            if (!provider.executable().isEmpty() || !provider.arguments().isEmpty()) throw new IllegalArgumentException("Native providers do not execute a configured CLI");
        } else {
            if (!provider.endpoint().isEmpty() || !provider.apiKey().isEmpty() || !provider.apiKeyEnvironment().isEmpty()
                    || provider.allowLoopbackHttp()) throw new IllegalArgumentException("CLI provider authentication belongs to its official CLI; native credentials/endpoints are not accepted");
            printable(provider.executable(), 4096, false, "Executable");
            if (provider.arguments().size() > 32) throw new IllegalArgumentException("At most 32 explicit CLI arguments are supported");
            int total = 0;
            for (String argument : provider.arguments()) { printable(argument, 8192, true, "CLI argument"); total += argument.length(); }
            if (total > 16384) throw new IllegalArgumentException("CLI argument content exceeds the supported bound");
        }
        Objects.requireNonNull(provider.createdAt()); Objects.requireNonNull(provider.updatedAt());
    }

    private static void validateModel(Provider provider, Model model) {
        Objects.requireNonNull(model.id());
        if (model.revision() < 1 || !provider.id().equals(model.providerId())) throw new IllegalArgumentException("Invalid model binding");
        printable(model.name(), 120, false, "Model label");
        printable(model.model(), provider.kind().equals("native-api") ? 256 : 200, !provider.kind().equals("native-api"), "Model identifier");
        price(model.inputPricePerMillion()); price(model.outputPricePerMillion()); currency(model.currency());
        if ((model.inputPricePerMillion() == null) != (model.outputPricePerMillion() == null)) {
            throw new IllegalArgumentException("Configure both input and output prices, or leave both unknown");
        }
        if (!model.runtimeId().matches("workbench-[0-9a-f-]{36}")) throw new IllegalArgumentException("Invalid model runtime binding");
        if (provider.kind().equals("native-api")) nativeOptions(provider, model);
        else if (model.maxTurns() < 1 || model.maxToolCalls() < 1 || model.maxReportedTokens() < 1
                || model.maxCompletionTokens() < 1 || model.requestTimeoutSeconds() < 1) throw new IllegalArgumentException("Invalid model budget metadata");
        Objects.requireNonNull(model.createdAt()); Objects.requireNonNull(model.updatedAt());
    }

    private static void validateTemplate(Provider provider, Template template) {
        Objects.requireNonNull(template.id()); Objects.requireNonNull(template.modelId());
        if (template.revision() < 1) throw new IllegalArgumentException("Invalid template revision");
        printable(template.name(), 120, false, "Template name");
        if (template.instructions() == null || template.instructions().length() > 8192 || template.instructions().indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Template instructions must be at most 8192 characters without NUL");
        }
        final ProfileRuntime.Policy policy;
        try { policy = ProfileRuntime.Policy.valueOf(template.approvalPolicy()); }
        catch (RuntimeException invalid) { throw new IllegalArgumentException("Approval policy must be ASK, AUTO_READ or READ_ONLY"); }
        if (!provider.kind().equals("native-api") && policy != ProfileRuntime.Policy.ASK) {
            throw new IllegalArgumentException("CLI adapters require ASK because their opaque tool execution cannot enforce native tool categories");
        }
        if (!template.runtimeId().matches("workbench-[0-9a-f-]{36}")) throw new IllegalArgumentException("Invalid template runtime binding");
        Objects.requireNonNull(template.createdAt()); Objects.requireNonNull(template.updatedAt());
    }

    private static void validateState(State state) {
        if (state.formatVersion() != 1 || state.revision() < 0) throw new IllegalArgumentException("Unsupported workbench configuration format");
        state.providers().forEach((id, provider) -> { if (!id.equals(provider.id())) throw new IllegalArgumentException("Provider identity mismatch"); validateProvider(provider); });
        state.models().forEach((id, model) -> {
            Provider provider = state.providers().get(model.providerId());
            if (provider == null || !id.equals(model.id())) throw new IllegalArgumentException("Model catalog reference is invalid");
            validateModel(provider, model);
            Profile current = state.profiles().get(model.runtimeId());
            if (current == null || current.template() != null || !current.selectable() || !current.model().equals(model)
                    || !current.provider().equals(provider) || current.enabled() != provider.enabled()) throw new IllegalArgumentException("Model profile is not its current immutable binding");
        });
        state.templates().forEach((id, template) -> {
            Model model = state.models().get(template.modelId());
            if (model == null || !id.equals(template.id())) throw new IllegalArgumentException("Template catalog reference is invalid");
            Provider provider = state.providers().get(model.providerId());
            validateTemplate(provider, template);
            Profile current = state.profiles().get(template.runtimeId());
            if (current == null || !current.selectable() || !template.equals(current.template()) || !current.model().equals(model)
                    || !current.provider().equals(provider) || current.enabled() != provider.enabled()) throw new IllegalArgumentException("Template profile is not its current immutable binding");
        });
        state.profiles().forEach((id, profile) -> {
            if (!id.equals(profile.runtimeId())) throw new IllegalArgumentException("Archived profile identity mismatch");
            validateProvider(profile.provider()); validateModel(profile.provider(), profile.model());
            if (profile.template() != null) validateTemplate(profile.provider(), profile.template());
            if (!profile.fingerprint().equals(fingerprint(id, profile.provider(), profile.model(), profile.template()))) {
                throw new IllegalArgumentException("Archived profile fingerprint mismatch");
            }
        });
    }

    private List<Discovery> discovery() {
        List<Discovery> result = new ArrayList<>();
        for (String kind : List.of("codex", "claude-code", "opencode")) {
            String executable = kind.equals("claude-code") ? "claude" : kind;
            String path = findExecutable(executable);
            boolean configured = state.providers().values().stream().anyMatch(provider -> provider.kind().equals(kind));
            result.add(new Discovery(kind, path == null ? executable : path, path != null, configured,
                    path == null ? "Executable was not found in PATH or standard installation directories. Select its installed location."
                            : "Found locally; version, authentication and protocol availability require an explicit check."));
        }
        return List.copyOf(result);
    }

    private static String checkedExecutable(String value) {
        Path candidate = Path.of(value);
        boolean windows = System.getProperty("os.name", "").startsWith("Windows");
        if (!candidate.isAbsolute() || !Files.isRegularFile(candidate) || (!windows && !Files.isExecutable(candidate))) {
            throw new IllegalArgumentException("Choose an existing absolute executable path");
        }
        return candidate.normalize().toString();
    }

    private static String findExecutable(String executable) {
        return findExecutable(executable, System.getenv("PATH"), System.getProperty("user.home", ""),
                System.getProperty("os.name", ""), System.getenv("APPDATA"), System.getenv("LOCALAPPDATA"));
    }

    // Desktop launches do not inherit the login shell's PATH. Check bounded
    // conventional install locations without sourcing startup scripts, running
    // commands, or searching project-controlled relative paths.
    static String findExecutable(String executable, String path, String home, String os, String appData, String localAppData) {
        var directories = new java.util.LinkedHashSet<Path>();
        boolean windows = os.startsWith("Windows");
        if (path != null) for (String entry : path.split(java.io.File.pathSeparator)) addSearchDirectory(directories, entry);
        if (windows) {
            if (appData != null && !appData.isBlank()) addSearchDirectory(directories, Path.of(appData).resolve("npm").toString());
            if (localAppData != null && !localAppData.isBlank()) {
                addSearchDirectory(directories, Path.of(localAppData).resolve("Microsoft/WinGet/Links").toString());
            }
        } else {
            for (String entry : List.of("/opt/homebrew/bin", "/usr/local/bin", "/usr/bin")) addSearchDirectory(directories, entry);
        }
        if (home != null && !home.isBlank()) {
            Path root = Path.of(home);
            for (String entry : List.of(".local/bin", ".npm-global/bin", ".npm/bin", ".opencode/bin", ".bun/bin", ".volta/bin", ".local/share/pnpm")) {
                addSearchDirectory(directories, root.resolve(entry).toString());
            }
            Path nvm = root.resolve(".nvm/versions/node");
            if (!windows && Files.isDirectory(nvm)) try (var versions = Files.list(nvm)) {
                versions.filter(Files::isDirectory).filter(p -> p.getFileName().toString().matches("v[0-9]+\\.[0-9]+\\.[0-9]+"))
                        .sorted(Comparator.comparing((Path p) -> p.getFileName().toString(), Comparator.reverseOrder()))
                        .limit(64).forEach(p -> addSearchDirectory(directories, p.resolve("bin").toString()));
            } catch (IOException | RuntimeException ignored) { }
        }
        List<String> extensions = windows ? List.of(".exe", ".cmd", ".bat", "") : List.of("");
        for (Path directory : directories) for (String extension : extensions) try {
            Path candidate = directory.resolve(executable + extension);
            if (Files.isRegularFile(candidate) && (windows || Files.isExecutable(candidate))) return candidate.toAbsolutePath().normalize().toString();
        } catch (RuntimeException ignored) { }
        return null;
    }

    private static void addSearchDirectory(Set<Path> directories, String directory) {
        if (directory == null || directory.isBlank()) return;
        try {
            Path candidate = Path.of(directory);
            if (candidate.isAbsolute()) directories.add(candidate.normalize());
        } catch (RuntimeException ignored) { }
    }

    private static String fingerprint(String id, Provider provider, Model model, Template template) {
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("runtimeId", id); identity.put("provider", ProviderView.of(provider));
        identity.put("model", model); identity.put("template", template);
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(encode(identity))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static byte[] encode(Object value) {
        try { return JSON.writeValueAsBytes(value); }
        catch (IOException invalid) { throw new StoreException("Workbench configuration could not be encoded", invalid); }
    }
    private static String runtimeId() { return "workbench-" + UUID.randomUUID(); }
    private static BigDecimal price(BigDecimal value) {
        if (value == null) return null;
        // JSON floating-point nodes may retain a redundant trailing zero (1e-8 becomes 1.0E-8).
        // Validate the exact numeric value, not that serialization detail.
        value = value.stripTrailingZeros();
        if (value.signum() < 0 || value.scale() > 8 || value.precision() > 16 || value.compareTo(new BigDecimal("1000000")) > 0) {
            throw new IllegalArgumentException("Prices must be nonnegative decimals with at most eight fractional places");
        }
        return value;
    }
    private static String currency(String value) {
        String normalized = value == null || value.isBlank() ? "USD" : value.toUpperCase(Locale.ROOT);
        if (!normalized.matches("[A-Z]{3}")) throw new IllegalArgumentException("Currency requires a three-letter code");
        return normalized;
    }
    private static void printable(String value, int maximum, boolean empty, String field) {
        if (value == null || value.length() > maximum || (!empty && value.isBlank()) || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(field + " must be bounded printable text");
        }
    }
    @Override public synchronized void close() { files.close(); }
}
