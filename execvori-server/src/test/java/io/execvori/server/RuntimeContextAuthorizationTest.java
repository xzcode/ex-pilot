package io.execvori.server;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.ExecutionService;
import io.execvori.control.WorkspaceAuthorizationException;
import io.execvori.domain.Project;
import io.execvori.runtime.spi.AgentRuntime;
import io.execvori.runtime.spi.RuntimeAvailability;
import io.execvori.runtime.spi.RuntimeContextView;
import io.execvori.runtime.spi.RuntimeDescriptor;
import io.execvori.runtime.spi.RuntimeSession;
import io.execvori.runtime.spi.SessionRequest;
import io.execvori.storage.SqliteExecutionStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RuntimeContextAuthorizationTest {
    @TempDir Path directory;

    @Test
    void grantIsRequiredBeforePreviewAndRevocationDuringReadDiscardsTheResult() throws Exception {
        Path workspace = Files.createDirectory(directory.resolve("workspace")).toRealPath();
        PreviewRuntime runtime = new PreviewRuntime();
        try (SqliteExecutionStore store = new SqliteExecutionStore(directory.resolve("context.db"));
             ExecutionService service = new ExecutionService(store, 1, List.of(runtime))) {
            Project project = service.createProject("Context authority", workspace.toString());
            assertThrows(WorkspaceAuthorizationException.class, () -> service.runtimeContext(project.id(), "preview"));
            assertEquals(0, runtime.reads);
            service.authorizeWorkspace(project.id(), workspace.toString(), true);
            assertEquals("preview", service.runtimeContext(project.id(), "preview").runtimeId());
            assertEquals(workspace, runtime.scope);
            assertEquals(1, runtime.reads);
            runtime.duringRead = () -> service.authorizeWorkspace(project.id(), workspace.toString(), false);
            assertThrows(WorkspaceAuthorizationException.class, () -> service.runtimeContext(project.id(), "preview"));
            assertEquals(2, runtime.reads);
            assertFalse(service.workspaceAuthorization(project.id()).authorized());
            assertThrows(WorkspaceAuthorizationException.class, () -> service.runtimeContext(project.id(), "preview"));
            assertEquals(2, runtime.reads);
        }
    }

    @Test
    void fileInspectionDiscardsResultWhenAuthorizationIsRevokedDuringRead() throws Exception {
        Path workspace = Files.createDirectory(directory.resolve("file-workspace")).toRealPath();
        var attributes = Files.readAttributes(workspace, java.nio.file.attribute.BasicFileAttributes.class);
        org.junit.jupiter.api.Assumptions.assumeTrue(attributes.fileKey() != null);
        PreviewRuntime runtime = new PreviewRuntime();
        try (SqliteExecutionStore store = new SqliteExecutionStore(directory.resolve("files.db"));
             ExecutionService service = new ExecutionService(store, 1, List.of(runtime))) {
            Project project = service.createProject("File authority", workspace.toString());
            assertThrows(WorkspaceAuthorizationException.class,
                    () -> service.inspectWorkspace(project.id(), root -> { throw new AssertionError("No unauthorized read"); }));
            service.authorizeWorkspace(project.id(), workspace.toString(), true);
            assertEquals(workspace, service.inspectWorkspace(project.id(), root -> root));
            assertThrows(WorkspaceAuthorizationException.class, () -> service.inspectWorkspace(project.id(), root -> {
                service.authorizeWorkspace(project.id(), workspace.toString(), false);
                return "must not be returned";
            }));
        }
    }

    private static final class PreviewRuntime implements AgentRuntime {
        int reads;
        Path scope;
        Runnable duringRead = () -> { };
        @Override public RuntimeDescriptor descriptor() { return new RuntimeDescriptor("preview", "Fixture", "1", Set.of()); }
        @Override public RuntimeAvailability availability() {
            throw new AssertionError("Metadata preview must not probe provider availability");
        }
        @Override public RuntimeSession openSession(SessionRequest request) {
            throw new AssertionError("Metadata preview must not open a provider session");
        }
        @Override public RuntimeContextView context(SessionRequest request) {
            reads++; scope = request.project().workspace(); duringRead.run();
            return RuntimeContextView.unsupported("preview", scope.toString(), "Fixture has no executable extensions");
        }
        @Override public void close() { }
    }
}
