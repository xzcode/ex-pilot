package io.execvori.server;

import io.execvori.control.RuntimeUnavailableException;
import io.execvori.control.RecoveryConflictException;
import io.execvori.control.WorkspaceAuthorizationException;
import io.execvori.control.WorktreeConflictException;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.control.store.StoreNotFoundException;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ServerWebInputException;
import org.springframework.web.server.UnsupportedMediaTypeStatusException;

@RestControllerAdvice
class ApiExceptionHandler {
    @ExceptionHandler(RecoveryConflictException.class)
    ResponseEntity<ApiError> recoveryConflict(RecoveryConflictException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
                .body(new ApiError("RECOVERY_CONFLICT", exception.getMessage()));
    }

    @ExceptionHandler(WorktreeConflictException.class)
    ResponseEntity<ApiError> worktreeConflict(WorktreeConflictException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
                .body(new ApiError("WORKTREE_CONFLICT", exception.getMessage()));
    }

    @ExceptionHandler(WorkspaceAuthorizationException.class)
    ResponseEntity<ApiError> unauthorizedWorkspace() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .contentType(MediaType.APPLICATION_JSON).body(new ApiError("WORKSPACE_NOT_AUTHORIZED", "The workspace is not authorized for execution."));
    }

    @ExceptionHandler(RuntimeUnavailableException.class)
    ResponseEntity<ApiError> runtimeUnavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .contentType(MediaType.APPLICATION_JSON).body(new ApiError("RUNTIME_UNAVAILABLE", "The selected runtime is unavailable; inspect runtime status."));
    }

    @ExceptionHandler(StoreNotFoundException.class)
    ResponseEntity<ApiError> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_JSON).body(new ApiError("NOT_FOUND", "The requested resource does not exist."));
    }

    @ExceptionHandler(StoreConflictException.class)
    ResponseEntity<ApiError> conflict() {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .contentType(MediaType.APPLICATION_JSON).body(new ApiError("CONFLICT", "The action conflicts with the resource's current state."));
    }

    @ExceptionHandler(StoreException.class)
    ResponseEntity<ApiError> storageFailure() {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .contentType(MediaType.APPLICATION_JSON).body(new ApiError("STORAGE_ERROR", "The local data store could not complete the operation."));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ApiError> invalidArgument(IllegalArgumentException exception) {
        return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON).body(new ApiError("INVALID_ARGUMENT", exception.getMessage()));
    }

    @ExceptionHandler(ServerWebInputException.class)
    ResponseEntity<ApiError> invalidBody(ServerWebInputException exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof DataBufferLimitException) {
                return bodyTooLarge();
            }
        }
        return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON).body(new ApiError("INVALID_REQUEST", "A valid JSON request body is required."));
    }

    @ExceptionHandler(DataBufferLimitException.class)
    ResponseEntity<ApiError> bodyTooLarge() {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .contentType(MediaType.APPLICATION_JSON).body(new ApiError("REQUEST_TOO_LARGE", "Request body exceeds the configured 64 KiB limit."));
    }

    @ExceptionHandler(UnsupportedMediaTypeStatusException.class)
    ResponseEntity<ApiError> unsupportedMediaType() {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .contentType(MediaType.APPLICATION_JSON).body(new ApiError("UNSUPPORTED_MEDIA_TYPE", "Use Content-Type: application/json."));
    }
}
