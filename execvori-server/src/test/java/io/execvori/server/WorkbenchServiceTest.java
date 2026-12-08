package io.execvori.server;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static io.execvori.server.WorkbenchConfiguration.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.execvori.control.ExecutionService;
import io.execvori.control.RuntimeUnavailableException;
import io.execvori.control.WorkspaceAuthorizationException;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.AgentRuntime;
import io.execvori.runtime.stub.StubRuntime;
import io.execvori.storage.SqliteExecutionStore;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(40)
class WorkbenchServiceTest {
    @TempDir Path directory;

    @Test
    void encryptedCatalogRoundTripPinsOldSettingsAndRejectsStaleWrites() throws Exception {
        Path settings = directory.resolve("settings");
        String oldRuntime;
        String oldTemplate;
        long revision;
        try (Fixture fixture = new Fixture(directory.resolve("execution.db"), settings)) {
            var snapshot = fixture.workbench.saveProvider(provider(0, null, true, "fixture-secret-a", "http://127.0.0.1:1/v1/chat/completions"));
            UUID provider = snapshot.providers().getFirst().id();
            snapshot = fixture.workbench.saveModel(model(snapshot.revision(), null, provider, "model-a"));
            UUID model = snapshot.models().getFirst().id();
            oldRuntime = snapshot.models().getFirst().runtimeId();
            snapshot = fixture.workbench.saveTemplate(new TemplateInput(snapshot.revision(), null, "Review", model,
                    "Review the requested changes. Preserve user files.", "AUTO_READ"));
            oldTemplate = snapshot.templates().getFirst().runtimeId();
            snapshot = fixture.workbench.saveProvider(provider(snapshot.revision(), provider, true, "fixture-secret-b", "http://127.0.0.1:2/v1/chat/completions"));
            assertNotEquals(oldRuntime, snapshot.models().getFirst().runtimeId());
            assertNotEquals(oldTemplate, snapshot.templates().getFirst().runtimeId());
            assertTrue(snapshot.profiles().stream().filter(p -> p.runtimeId().equals(oldRuntime)).allMatch(p -> !p.selectable() && p.enabled()));
            assertTrue(snapshot.profiles().stream().filter(p -> p.runtimeId().equals(oldTemplate)).allMatch(p -> !p.selectable() && p.enabled()));
            byte[] encoded = Files.readAllBytes(settings.resolve("settings.bin"));
            String bytes = new String(encoded, StandardCharsets.ISO_8859_1);
            assertFalse(bytes.contains("fixture-secret-a")); assertFalse(bytes.contains("fixture-secret-b"));
            assertFalse(bytes.contains("Review the requested changes"));
            String publicJson = new ObjectMapper().findAndRegisterModules().writeValueAsString(snapshot);
            assertFalse(publicJson.contains("fixture-secret")); assertFalse(publicJson.contains("\"apiKey\""));
            assertTrue(publicJson.contains("\"hasApiKey\":true"));
            long current = snapshot.revision();
            assertThrows(StoreConflictException.class, () -> fixture.workbench.saveModel(model(current - 1, model, provider, "stale")));
            assertEquals(current, fixture.workbench.snapshot().revision());
            assertArrayEquals(encoded, Files.readAllBytes(settings.resolve("settings.bin")));
            snapshot = fixture.workbench.saveModel(model(current, model, provider, "model-b"));
            assertEquals("model-a", snapshot.profiles().stream().filter(p -> p.runtimeId().equals(oldRuntime)).findFirst().orElseThrow().model());
            assertEquals("model-b", snapshot.models().getFirst().model());
            revision = snapshot.revision();
        }
        try (Fixture restarted = new Fixture(directory.resolve("execution.db"), settings)) {
            var snapshot = restarted.workbench.snapshot();
            assertEquals(revision, snapshot.revision());
            assertEquals("model-b", snapshot.models().getFirst().model());
            assertTrue(snapshot.providers().getFirst().hasApiKey());
            assertTrue(snapshot.profiles().stream().anyMatch(p -> p.runtimeId().equals(oldRuntime) && !p.selectable()));
            assertTrue(snapshot.profiles().stream().anyMatch(p -> p.runtimeId().equals(oldTemplate) && !p.selectable()));
            assertEquals(snapshot.profiles().stream().filter(p -> p.selectable() && p.enabled()).count() + 1,
                    restarted.executions.runtimeStatuses().size());
        }
    }

    @Test
    void quickAgentAtomicallyCreatesProviderAndUsableModelWithoutPublishingCredentials() throws Exception {
        try (Fixture fixture = new Fixture(directory.resolve("quick.db"), directory.resolve("quick-settings"))) {
            var snapshot = fixture.workbench.quickAgent(0, "openai", "fixture-model", "quick-fixture-key", "", "");
            assertEquals(1, snapshot.revision());
            assertEquals(1, snapshot.providers().size());
            assertEquals(1, snapshot.models().size());
            assertEquals(1, snapshot.profiles().size());
            assertEquals("https://api.openai.com/v1/chat/completions", snapshot.providers().getFirst().endpoint());
            assertTrue(snapshot.providers().getFirst().hasApiKey());
            assertEquals(snapshot.providers().getFirst().id(), snapshot.models().getFirst().providerId());
            assertEquals("ASK", snapshot.profiles().getFirst().approvalPolicy());
            assertFalse(new ObjectMapper().findAndRegisterModules().writeValueAsString(snapshot).contains("quick-fixture-key"));
            assertThrows(StoreConflictException.class, () -> fixture.workbench.quickAgent(0, "openai", "duplicate", "key", "", ""));
            assertThrows(IllegalArgumentException.class, () -> fixture.workbench.quickAgent(1, "openai", "", "key", "", ""));
            assertThrows(IllegalArgumentException.class, () -> fixture.workbench.quickAgent(1, "openai", "model", "key", "https://unexpected.example/v1/chat/completions", ""));
            assertEquals(1, fixture.workbench.snapshot().revision());
            assertEquals(1, fixture.workbench.snapshot().providers().size());
            assertEquals(1, fixture.workbench.snapshot().models().size());
            assertThrows(IllegalArgumentException.class, () -> fixture.workbench.quickAgent(1, "codex", "", null, "", "", "relative/codex"));
            assertThrows(IllegalArgumentException.class, () -> fixture.workbench.quickAgent(1, "openai", "fixture", "key", "", "", "/tmp/agent"));
            assertEquals(1, fixture.workbench.snapshot().revision());
        }
    }

    @Test
    void discoveryFindsUserInstallationWithoutLoginShellAndIgnoresRelativePaths() throws Exception {
        boolean windows = System.getProperty("os.name", "").startsWith("Windows");
        Path bin = Files.createDirectories(directory.resolve(".local/bin"));
        Path executable = Files.writeString(bin.resolve(windows ? "fixture-agent.exe" : "fixture-agent"), "not executed");
        if (!windows) assertTrue(executable.toFile().setExecutable(true));
        assertEquals(executable.toString(), WorkbenchService.findExecutable("fixture-agent", "relative", directory.toString(),
                System.getProperty("os.name"), null, null));
        assertNull(WorkbenchService.findExecutable("nonexistent-fixture-agent", "relative", directory.toString(),
                System.getProperty("os.name"), null, null));
    }

    @Test
    void catalogRemovalPreservesHistoryAndProviderDeletionDisablesArchivedProfiles() throws Exception {
        try (Fixture fixture = new Fixture(directory.resolve("delete.db"), directory.resolve("delete-settings"))) {
            var snapshot = fixture.workbench.saveProvider(provider(0, null, true, "secret", "http://127.0.0.1:1/v1/chat/completions"));
            UUID provider = snapshot.providers().getFirst().id();
            snapshot = fixture.workbench.saveModel(model(snapshot.revision(), null, provider, "model"));
            UUID model = snapshot.models().getFirst().id();
            snapshot = fixture.workbench.saveTemplate(new TemplateInput(snapshot.revision(), null, "Read only", model, "", "READ_ONLY"));
            UUID template = snapshot.templates().getFirst().id();
            long before = snapshot.revision();
            assertThrows(StoreConflictException.class, () -> fixture.workbench.deleteProvider(provider, before));
            assertThrows(StoreConflictException.class, () -> fixture.workbench.deleteModel(model, before));
            snapshot = fixture.workbench.deleteTemplate(template, before);
            snapshot = fixture.workbench.deleteModel(model, snapshot.revision());
            assertTrue(snapshot.models().isEmpty()); assertTrue(snapshot.templates().isEmpty());
            assertEquals(2, snapshot.profiles().size());
            assertTrue(snapshot.profiles().stream().allMatch(p -> !p.selectable() && p.enabled()));
            snapshot = fixture.workbench.deleteProvider(provider, snapshot.revision());
            assertTrue(snapshot.providers().isEmpty());
            assertTrue(snapshot.profiles().stream().allMatch(p -> !p.selectable() && !p.enabled()));
            assertTrue(fixture.executions.runtimeStatuses().stream().filter(s -> s.id().startsWith("workbench-")).noneMatch(s -> s.available()));
        }
    }

    @Test
    void explicitProviderDisableIsAtomicWhileAnActualConfiguredRunAwaitsApproval() throws Exception {
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicBoolean toolResultSeen = new AtomicBoolean();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            boolean hasToolResult = false;
            for (var message : new ObjectMapper().readTree(exchange.getRequestBody()).path("messages")) {
                if ("tool".equals(message.path("role").asText())
                        && "read_once".equals(message.path("tool_call_id").asText())) hasToolResult = true;
            }
            toolResultSeen.set(hasToolResult);
            String response = (hasToolResult
                    ? "data: {\"id\":\"fixture\",\"object\":\"chat.completion.chunk\",\"model\":\"fixture-model\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"The file request was declined. No further tools are needed.\"},\"finish_reason\":\"stop\"}]}\n\n"
                    : "data: {\"id\":\"fixture\",\"object\":\"chat.completion.chunk\",\"model\":\"fixture-model\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"tool_calls\":[{\"index\":0,\"id\":\"read_once\",\"type\":\"function\",\"function\":{\"name\":\"read_file\",\"arguments\":\"{\\\"path\\\":\\\"notes.txt\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\n")
                    + "data: {\"id\":\"fixture\",\"object\":\"chat.completion.chunk\",\"model\":\"fixture-model\",\"choices\":[],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5,\"total_tokens\":15}}\n\n"
                    + "data: [DONE]\n\n";
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            byte[] content = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, content.length); exchange.getResponseBody().write(content); exchange.close();
        });
        server.start();
        Path settings = directory.resolve("busy-settings");
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions";
        try (Fixture fixture = new Fixture(directory.resolve("busy.db"), settings)) {
            var snapshot = fixture.workbench.saveProvider(provider(0, null, true, "private-fixture-key", endpoint));
            UUID provider = snapshot.providers().getFirst().id();
            snapshot = fixture.workbench.saveModel(model(snapshot.revision(), null, provider, "fixture-model"));
            String runtimeId = snapshot.models().getFirst().runtimeId();
            assumeTrue(fixture.executions.runtimeStatuses().stream().anyMatch(status -> status.id().equals(runtimeId) && status.available()),
                    "The native file profile requires supported POSIX secure directory operations");
            Path workspace = Files.createDirectory(directory.resolve("workspace")).toRealPath();
            Files.writeString(workspace.resolve("notes.txt"), "Isolated fixture notes");
            var project = fixture.executions.createProject("Fixture", workspace.toString());
            fixture.executions.authorizeWorkspace(project.id(), workspace.toString(), true);
            var session = fixture.executions.createSession(project.id(), runtimeId);
            var run = fixture.executions.startRun(session.id(), "Read the isolated fixture notes", "normal");
            await(fixture.executions, run.run().id(), RunState.WAITING_APPROVAL);
            long before = snapshot.revision();
            byte[] encrypted = Files.readAllBytes(settings.resolve("settings.bin"));
            assertThrows(StoreConflictException.class, () -> fixture.workbench.saveProvider(provider(before, provider, false, null, endpoint)));
            assertEquals(before, fixture.workbench.snapshot().revision());
            assertArrayEquals(encrypted, Files.readAllBytes(settings.resolve("settings.bin")));
            assertEquals("Bearer private-fixture-key", authorization.get());
            var approval = fixture.executions.approvals(run.run().id()).getFirst();
            fixture.executions.decide(approval.id(), false);
            await(fixture.executions, run.run().id(), RunState.SUCCEEDED);
            assertTrue(toolResultSeen.get());
            // The control-plane worker also relinquishes its active session before configuration revocation.
            Snapshot disabled = null;
            for (int i = 0; i < 100 && disabled == null; i++) {
                try { disabled = fixture.workbench.saveProvider(provider(before, provider, false, null, endpoint)); }
                catch (StoreConflictException cleanup) { TimeUnit.MILLISECONDS.sleep(20); }
            }
            assertNotNull(disabled);
            assertTrue(disabled.profiles().stream().noneMatch(ProfileView::enabled));
        } finally { server.stop(0); }
    }

    @Test
    void corruptedOrMissingEncryptedStateIsNeverReinitialized() throws Exception {
        Path settings = directory.resolve("corrupt-settings");
        try (WorkbenchService service = new WorkbenchService(settings)) { assertEquals(0, service.snapshot().revision()); }
        Path data = settings.resolve("settings.bin");
        byte[] original = Files.readAllBytes(data);
        byte[] corrupt = original.clone(); corrupt[corrupt.length - 1] ^= 1;
        Files.write(data, corrupt);
        assertThrows(StoreException.class, () -> new WorkbenchService(settings));
        assertArrayEquals(corrupt, Files.readAllBytes(data));
        Files.write(data, original);
        Files.delete(data);
        assertThrows(StoreException.class, () -> new WorkbenchService(settings));
        assertFalse(Files.exists(data));
    }

    @Test
    void ownershipRejectsCompetingOpenAndHardLinkedCredentialKey() throws Exception {
        Path settings = directory.resolve("ownership-settings");
        try (WorkbenchService service = new WorkbenchService(settings)) {
            assertThrows(StoreException.class, () -> new WorkbenchService(settings));
            assertEquals(0, service.snapshot().revision());
        }
        Path alias = directory.resolve("key-alias");
        Files.createLink(alias, settings.resolve("settings.key"));
        assertThrows(StoreException.class, () -> new WorkbenchService(settings));
        assertEquals(32, Files.size(alias));
        Files.delete(alias);
        try (WorkbenchService restored = new WorkbenchService(settings)) { assertEquals(0, restored.snapshot().revision()); }
    }

    @Test
    void privateFileChangesAbortPersistenceWithoutChangingRegistryOrRevision() throws Exception {
        assumeTrue(directory.getFileSystem().supportedFileAttributeViews().contains("posix"));
        Path settings = directory.resolve("permissions-settings");
        try (Fixture fixture = new Fixture(directory.resolve("permissions.db"), settings)) {
            Path key = settings.resolve("settings.key");
            Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-r-----"));
            assertThrows(StoreException.class, () -> fixture.workbench.saveProvider(provider(0, null, true, "secret", "http://127.0.0.1:1/v1/chat/completions")));
            assertEquals(1, fixture.executions.runtimeStatuses().size());
            Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-------"));
            assertEquals(0, fixture.workbench.snapshot().revision());
            assertEquals(1, fixture.workbench.saveProvider(provider(0, null, true, "secret", "http://127.0.0.1:1/v1/chat/completions")).revision());
        }
    }

    @Test
    void renameThenLostAcknowledgementBlocksConfiguredStartsUntilRestartLoadsCommittedState() throws Exception {
        AtomicBoolean loseAcknowledgement = new AtomicBoolean();
        Path settings = directory.resolve("uncertain-settings");
        Path database = directory.resolve("uncertain.db");
        long committedRevision;
        try (Fixture fixture = new Fixture(database, settings, (source, destination) -> {
            Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            if (loseAcknowledgement.get()) throw new java.io.IOException("Injected loss after completed rename");
        })) {
            var snapshot = fixture.workbench.saveProvider(provider(0, null, true, "private", "http://127.0.0.1:1/v1/chat/completions"));
            UUID provider = snapshot.providers().getFirst().id();
            snapshot = fixture.workbench.saveModel(model(snapshot.revision(), null, provider, "model"));
            String runtime = snapshot.models().getFirst().runtimeId();
            long before = snapshot.revision();
            loseAcknowledgement.set(true);
            assertThrows(StoreException.class, () -> fixture.workbench.saveProvider(provider(before, provider, false, null, "http://127.0.0.1:1/v1/chat/completions")));
            assertThrows(StoreException.class, fixture.workbench::snapshot);
            assertTrue(fixture.executions.runtimeStatuses().stream().filter(s -> s.id().equals(runtime)).noneMatch(s -> s.available()));
            Path workspace = Files.createDirectory(directory.resolve("uncertain-workspace")).toRealPath();
            var project = fixture.executions.createProject("Uncertain config", workspace.toString());
            assertThrows(RuntimeUnavailableException.class, () -> fixture.executions.createSession(project.id(), runtime));
            assertThrows(StoreException.class, () -> fixture.workbench.saveProvider(provider(before, provider, true, null, "http://127.0.0.1:1/v1/chat/completions")));
            committedRevision = before + 1;
        }
        try (Fixture recovered = new Fixture(database, settings)) {
            assertEquals(committedRevision, recovered.workbench.snapshot().revision());
            assertFalse(recovered.workbench.snapshot().providers().getFirst().enabled());
            assertTrue(recovered.workbench.snapshot().profiles().stream().noneMatch(ProfileView::enabled));
        }
    }

    @Test
    void typedSettingsRejectUnknownFieldsAndUnenforceableCliPolicies() throws Exception {
        try (Fixture fixture = new Fixture(directory.resolve("types.db"), directory.resolve("types-settings"))) {
            var controller = new WorkbenchConfigurationController(fixture.workbench);
            assertThrows(IllegalArgumentException.class, () -> controller.provider(new ObjectMapper().readTree("{\"expectedRevision\":0,\"name\":\"bad\",\"kind\":\"native-api\",\"admin\":true}")));
            var snapshot = fixture.workbench.saveProvider(new ProviderInput(0, null, "CLI", "codex", false, "", "", null,
                    false, false, "unconfigured-codex-fixture", List.of(), 20, 300));
            UUID provider = snapshot.providers().getFirst().id();
            snapshot = fixture.workbench.saveModel(model(snapshot.revision(), null, provider, ""));
            UUID model = snapshot.models().getFirst().id();
            long revision = snapshot.revision();
            assertThrows(IllegalArgumentException.class, () -> fixture.workbench.saveTemplate(new TemplateInput(revision, null,
                    "Unsafe opaque policy", model, "", "AUTO_READ")));
            assertEquals(revision, fixture.workbench.snapshot().revision());
        }
    }

    @Test
    void jsonPricesAcceptEightFractionalPlacesAndRejectNonzeroNinthPlacesWithoutChangingSettings() throws Exception {
        try (Fixture fixture = new Fixture(directory.resolve("prices.db"), directory.resolve("prices-settings"))) {
            var controller = new WorkbenchConfigurationController(fixture.workbench);
            var mapper = new ObjectMapper();
            var snapshot = fixture.workbench.saveProvider(new ProviderInput(0, null, "Price fixture", "codex", false,
                    "", "", null, false, false, "unconfigured-price-fixture", List.of(), 20, 300));
            var body = mapper.readTree("""
                    {"expectedRevision":%d,"providerId":"%s","name":"Small price","model":"fixture",
                     "inputPricePerMillion":1e-8,"outputPricePerMillion":1e-8,"currency":"USD"}
                    """.formatted(snapshot.revision(), snapshot.providers().getFirst().id()));
            snapshot = controller.model(body).block();
            assertNotNull(snapshot);
            assertEquals(new BigDecimal("0.00000001"), snapshot.models().getFirst().inputPricePerMillion());
            assertEquals(new BigDecimal("0.00000001"), snapshot.models().getFirst().outputPricePerMillion());
            long revision = snapshot.revision();
            byte[] encoded = Files.readAllBytes(fixture.workbench.directory().resolve("settings.bin"));
            for (String field : List.of("inputPricePerMillion", "outputPricePerMillion")) {
                var invalid = (com.fasterxml.jackson.databind.node.ObjectNode) body.deepCopy();
                invalid.put("expectedRevision", revision);
                invalid.set(field, mapper.readTree("1e-9"));
                assertThrows(IllegalArgumentException.class, () -> controller.model(invalid).block());
                assertEquals(revision, fixture.workbench.snapshot().revision());
                assertArrayEquals(encoded, Files.readAllBytes(fixture.workbench.directory().resolve("settings.bin")));
            }
        }
    }

    @Test
    void privateSettingsCannotBeExposedThroughAnOverlappingWorkspaceGrant() throws Exception {
        Path settings = directory.resolve("protected-settings");
        try (Fixture fixture = new Fixture(directory.resolve("protected.db"), settings)) {
            Path parent = directory.toRealPath();
            var broad = fixture.executions.createProject("Contains settings", parent.toString());
            assertThrows(WorkspaceAuthorizationException.class, () -> fixture.executions.authorizeWorkspace(broad.id(), parent.toString(), true));
            Path child = Files.createDirectory(settings.resolve("inside")).toRealPath();
            var nested = fixture.executions.createProject("Inside settings", child.toString());
            assertThrows(WorkspaceAuthorizationException.class, () -> fixture.executions.authorizeWorkspace(nested.id(), child.toString(), true));
            Path sibling = Files.createDirectory(directory.resolve("ordinary-project")).toRealPath();
            var ordinary = fixture.executions.createProject("Separate project", sibling.toString());
            assertTrue(fixture.executions.authorizeWorkspace(ordinary.id(), sibling.toString(), true).authorized());
        }
    }

    private static ProviderInput provider(long revision, UUID id, boolean enabled, String key, String endpoint) {
        return new ProviderInput(revision, id, "Fixture native", "native-api", enabled, endpoint, "", key, false,
                true, "", List.of(), 30, 300);
    }
    private static ModelInput model(long revision, UUID id, UUID provider, String model) {
        return new ModelInput(revision, id, provider, "Configured model", model, 8, 24, 100000, 4096, 30,
                new BigDecimal("1.25"), new BigDecimal("2.5"), "USD");
    }
    private static void await(ExecutionService service, UUID run, RunState target) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline && service.run(run).run().state() != target) TimeUnit.MILLISECONDS.sleep(20);
        assertEquals(target, service.run(run).run().state());
    }
    private static final class Fixture implements AutoCloseable {
        final SqliteExecutionStore store;
        final WorkbenchService workbench;
        final ExecutionService executions;
        Fixture(Path database, Path settings) {
            this(database, settings, null);
        }
        Fixture(Path database, Path settings, WorkbenchFiles.Publisher publisher) {
            store = new SqliteExecutionStore(database);
            workbench = new WorkbenchService(settings, publisher);
            List<AgentRuntime> runtimes = new ArrayList<>(List.of(new StubRuntime()));
            runtimes.addAll(workbench.runtimes());
            executions = new ExecutionService(store, 2, runtimes, List.of(workbench.directory()));
            workbench.attach(executions);
        }
        @Override public void close() { executions.close(); workbench.close(); store.close(); }
    }
}
