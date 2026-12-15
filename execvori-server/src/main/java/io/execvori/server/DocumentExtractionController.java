package io.execvori.server;

import io.execvori.control.store.AttachmentStore;
import io.execvori.control.store.ExecutionStore;
import java.util.UUID;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Local console preview only: accepts explicitly supplied bytes or a selected session attachment. */
@RestController
class DocumentExtractionController {
    private final DocumentExtractionService documents;
    private final AttachmentStore attachments;
    DocumentExtractionController(DocumentExtractionService documents, ExecutionStore store) {
        this.documents = documents;
        this.attachments = (AttachmentStore) store;
    }

    @PostMapping(value="/api/v1/documents/extract", consumes=MediaType.APPLICATION_OCTET_STREAM_VALUE,
            produces=MediaType.APPLICATION_JSON_VALUE)
    Mono<DocumentExtractionService.Preview> extract(@RequestParam String name,
            @RequestHeader("X-Content-SHA256") String sha256, ServerWebExchange exchange) {
        DocumentExtractionService.format(name);
        requireDigest(sha256);
        int max = DocumentExtractionService.MAX_FILE_BYTES;
        if (exchange.getRequest().getHeaders().getContentLength() > max) throw tooLarge();
        return DataBufferUtils.join(exchange.getRequest().getBody(), max)
                .map(buffer -> {
                    try {
                        if (buffer.readableByteCount() > max) throw tooLarge();
                        byte[] bytes = new byte[buffer.readableByteCount()];
                        buffer.read(bytes);
                        return bytes;
                    } finally { DataBufferUtils.release(buffer); }
                })
                .defaultIfEmpty(new byte[0])
                .onErrorMap(DataBufferLimitException.class, error -> tooLarge())
                .flatMap(bytes -> Mono.fromCallable(() -> documents.extract(name, bytes, sha256))
                        .subscribeOn(Schedulers.boundedElastic()));
    }

    @PostMapping(value="/api/v1/sessions/{sessionId}/attachments/{id}/extract",
            produces=MediaType.APPLICATION_JSON_VALUE)
    Mono<DocumentExtractionService.Preview> extractStored(@PathVariable UUID sessionId, @PathVariable UUID id,
            @RequestHeader("X-Content-SHA256") String sha256) {
        requireDigest(sha256);
        return Mono.fromCallable(() -> {
            var selected = attachments.readAttachment(sessionId, id);
            return documents.extract(selected.metadata().name(), selected.bytes(), sha256);
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private static void requireDigest(String sha256) {
        if (!sha256.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("A lowercase SHA-256 is required");
    }

    private static ResponseStatusException tooLarge() {
        return new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Document exceeds the 10 MiB extraction limit");
    }
}
