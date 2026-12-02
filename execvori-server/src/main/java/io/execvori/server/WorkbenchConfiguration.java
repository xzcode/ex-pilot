package io.execvori.server;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Persistence records are encrypted as a whole and never returned by a controller. */
final class WorkbenchConfiguration {
    private WorkbenchConfiguration() { }

    record State(int formatVersion, long revision, Map<UUID, Provider> providers, Map<UUID, Model> models,
                 Map<UUID, Template> templates, Map<String, Profile> profiles) {
        State {
            providers = Map.copyOf(providers); models = Map.copyOf(models);
            templates = Map.copyOf(templates); profiles = Map.copyOf(profiles);
        }
        static State empty() { return new State(1, 0, Map.of(), Map.of(), Map.of(), Map.of()); }
    }

    record Provider(UUID id, long revision, String name, String kind, boolean enabled, String endpoint,
                    String apiKeyEnvironment, String apiKey, boolean allowLoopbackHttp, String executable,
                    List<String> arguments, int startupTimeoutSeconds, int runTimeoutSeconds,
                    Instant createdAt, Instant updatedAt) {
        Provider { arguments = List.copyOf(arguments); }
        @Override public String toString() { return "Provider[id=" + id + ", kind=" + kind + ", credentials=redacted]"; }
    }

    record Model(UUID id, long revision, UUID providerId, String name, String model, int maxTurns,
                 int maxToolCalls, long maxReportedTokens, int maxCompletionTokens, int requestTimeoutSeconds,
                 BigDecimal inputPricePerMillion, BigDecimal outputPricePerMillion, String currency,
                 String runtimeId, Instant createdAt, Instant updatedAt) { }

    record Template(UUID id, long revision, String name, UUID modelId, String instructions, String approvalPolicy,
                    String runtimeId, Instant createdAt, Instant updatedAt) { }

    record Profile(String runtimeId, Provider provider, Model model, Template template,
                   boolean selectable, boolean enabled, String fingerprint) {
        Profile retire(boolean disable) {
            return new Profile(runtimeId, provider, model, template, false, enabled && !disable, fingerprint);
        }
        @Override public String toString() { return "Profile[runtimeId=" + runtimeId + ", credentials=redacted]"; }
    }

    record ProviderInput(long expectedRevision, UUID id, String name, String kind, boolean enabled,
                         String endpoint, String apiKeyEnvironment, String apiKey, boolean clearApiKey,
                         boolean allowLoopbackHttp, String executable, List<String> arguments,
                         int startupTimeoutSeconds, int runTimeoutSeconds) {
        @Override public String toString() { return "ProviderInput[id=" + id + ", credentials=redacted]"; }
    }

    record ModelInput(long expectedRevision, UUID id, UUID providerId, String name, String model, int maxTurns,
                      int maxToolCalls, long maxReportedTokens, int maxCompletionTokens, int requestTimeoutSeconds,
                      BigDecimal inputPricePerMillion, BigDecimal outputPricePerMillion, String currency) { }

    record TemplateInput(long expectedRevision, UUID id, String name, UUID modelId, String instructions,
                         String approvalPolicy) { }

    record ProviderView(UUID id, long revision, String name, String kind, boolean enabled, String endpoint,
                        String apiKeyEnvironment, boolean hasApiKey, boolean allowLoopbackHttp, String executable,
                        List<String> arguments, int startupTimeoutSeconds, int runTimeoutSeconds,
                        Instant createdAt, Instant updatedAt) {
        static ProviderView of(Provider p) {
            return new ProviderView(p.id(), p.revision(), p.name(), p.kind(), p.enabled(), p.endpoint(),
                    p.apiKeyEnvironment(), !p.apiKey().isEmpty(), p.allowLoopbackHttp(), p.executable(), p.arguments(),
                    p.startupTimeoutSeconds(), p.runTimeoutSeconds(), p.createdAt(), p.updatedAt());
        }
    }

    record ProfileView(String runtimeId, UUID providerId, UUID modelId, UUID templateId, String name,
                       String baseRuntimeId, String model, boolean selectable, boolean enabled, String instructions,
                       String approvalPolicy, BigDecimal inputPricePerMillion, BigDecimal outputPricePerMillion,
                       String currency) {
        static ProfileView of(Profile p) {
            return new ProfileView(p.runtimeId(), p.provider().id(), p.model().id(), p.template() == null ? null : p.template().id(),
                    p.template() == null ? p.model().name() : p.template().name(), p.provider().kind(), p.model().model(),
                    p.selectable(), p.enabled(), p.template() == null ? "" : p.template().instructions(),
                    p.template() == null ? "ASK" : p.template().approvalPolicy(), p.model().inputPricePerMillion(),
                    p.model().outputPricePerMillion(), p.model().currency());
        }
    }

    record Discovery(String kind, String executable, boolean found, boolean configured, String message) { }
    record Probe(UUID providerId, String kind, boolean available, String version, String message, Instant checkedAt) { }
    record Snapshot(long revision, List<ProviderView> providers, List<Model> models, List<Template> templates,
                    List<ProfileView> profiles, List<Discovery> discovery) { }
}
