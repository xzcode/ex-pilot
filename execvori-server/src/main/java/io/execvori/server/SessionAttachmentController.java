package io.execvori.server;

import io.execvori.control.store.AttachmentStore;
import io.execvori.control.store.ExecutionStore;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Same-origin local console only; stores explicitly supplied bytes, never reads workspace paths. */
@RestController
@RequestMapping("/api/v1/sessions/{sessionId}/attachments")
class SessionAttachmentController {
    private final AttachmentStore attachments;
    private final AttachmentStore.Limits limits;

    SessionAttachmentController(ExecutionStore store,
            @Value("${execvori.attachments.max-file-bytes:10485760}") int maxFileBytes,
            @Value("${execvori.attachments.max-session-bytes:104857600}") long maxSessionBytes,
            @Value("${execvori.attachments.max-total-bytes:1073741824}") long maxTotalBytes,
            @Value("${execvori.attachments.max-session-count:1000}") int maxSessionCount) {
        if (!(store instanceof AttachmentStore attachmentStore))
            throw new IllegalStateException("Local attachment storage is unavailable");
        attachments = attachmentStore;
        limits = new AttachmentStore.Limits(maxFileBytes, maxSessionBytes, maxTotalBytes, maxSessionCount);
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    Mono<List<AttachmentStore.Metadata>> list(@PathVariable UUID sessionId,
            @RequestParam(defaultValue = "100") int limit, @RequestParam(defaultValue = "0") long offset) {
        return blocking(() -> attachments.listAttachments(sessionId, limit, offset));
    }

    @PostMapping(value = "/{id}", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    Mono<AttachmentStore.Metadata> stage(@PathVariable UUID sessionId, @PathVariable UUID id,
            @RequestParam String name,
            @RequestParam(defaultValue = MediaType.APPLICATION_OCTET_STREAM_VALUE) String mediaType,
            @RequestHeader("X-Content-SHA256") String sha256, ServerWebExchange exchange) {
        AttachmentStore.validateName(name);
        AttachmentStore.validateMediaType(mediaType);
        if (!sha256.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("A lowercase SHA-256 is required");
        if (exchange.getRequest().getHeaders().getContentLength() > limits.maxFileBytes()) throw tooLarge();
        return DataBufferUtils.join(exchange.getRequest().getBody(), limits.maxFileBytes())
                .map(buffer -> {
                    try {
                        if (buffer.readableByteCount() > limits.maxFileBytes()) throw tooLarge();
                        byte[] bytes = new byte[buffer.readableByteCount()];
                        buffer.read(bytes);
                        return bytes;
                    } finally { DataBufferUtils.release(buffer); }
                })
                .defaultIfEmpty(new byte[0])
                .onErrorMap(DataBufferLimitException.class, error -> tooLarge())
                .flatMap(bytes -> blocking(() -> attachments.stageAttachment(sessionId, id, name, mediaType,
                        sha256, bytes, Instant.now(), limits)));
    }

    @GetMapping(value = "/{id}/content", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    Mono<ResponseEntity<byte[]>> download(@PathVariable UUID sessionId, @PathVariable UUID id) {
        return blocking(() -> {
            var content = attachments.readAttachment(sessionId, id);
            // Never serve user-controlled HTML, SVG or other active content inline at the management origin.
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .headers(headers -> {
                        headers.setContentDisposition(ContentDisposition.attachment()
                                .filename(content.metadata().name(), StandardCharsets.UTF_8).build());
                        headers.set("X-Content-Type-Options", "nosniff");
                        headers.set("X-Content-SHA256", content.metadata().sha256());
                    })
                    .body(content.bytes());
        });
    }

    @DeleteMapping("/{id}")
    Mono<ResponseEntity<Void>> delete(@PathVariable UUID sessionId, @PathVariable UUID id) {
        return blocking(() -> {
            attachments.deleteStagedAttachment(sessionId, id);
            return ResponseEntity.noContent().<Void>build();
        });
    }

    private static ResponseStatusException tooLarge() {
        return new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Attachment exceeds the configured file limit");
    }

    private static <T> Mono<T> blocking(Callable<T> operation) {
        return Mono.fromCallable(operation).subscribeOn(Schedulers.boundedElastic());
    }
}
