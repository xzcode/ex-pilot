package io.execvori.server;

import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ServerWebInputException;
import org.springframework.web.server.UnsupportedMediaTypeStatusException;

@RestControllerAdvice
class ApiExceptionHandler {
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ApiError> invalidArgument(IllegalArgumentException exception) {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_ARGUMENT", exception.getMessage()));
    }

    @ExceptionHandler(ServerWebInputException.class)
    ResponseEntity<ApiError> invalidBody(ServerWebInputException exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof DataBufferLimitException) {
                return bodyTooLarge();
            }
        }
        return ResponseEntity.badRequest().body(new ApiError("INVALID_REQUEST", "A valid JSON request body is required."));
    }

    @ExceptionHandler(DataBufferLimitException.class)
    ResponseEntity<ApiError> bodyTooLarge() {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(new ApiError("REQUEST_TOO_LARGE", "Request body exceeds the configured 64 KiB limit."));
    }

    @ExceptionHandler(UnsupportedMediaTypeStatusException.class)
    ResponseEntity<ApiError> unsupportedMediaType() {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(new ApiError("UNSUPPORTED_MEDIA_TYPE", "Use Content-Type: application/json."));
    }
}
