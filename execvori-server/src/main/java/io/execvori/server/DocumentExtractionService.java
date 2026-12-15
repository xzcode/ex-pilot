package io.execvori.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.execvori.control.store.AttachmentStore;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Local-only document preview using a bounded child JVM. No provider call or task mutation. */
@Service
class DocumentExtractionService {
    static final int MAX_FILE_BYTES = DocumentExtractionWorker.MAX_FILE_BYTES;
    // Worst-case JSON escaping of the 128 Ki UTF-16 excerpt plus envelope.
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final int TIMEOUT_SECONDS = 30;
    private final Semaphore slots = new Semaphore(1);
    private final ObjectMapper json = new ObjectMapper();

    record Preview(String name, String sha256, String format, String text, boolean truncated) { }

    static String format(String name) {
        AttachmentStore.validateName(name);
        int dot = name.lastIndexOf('.');
        String format = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!List.of("pdf", "docx", "xlsx").contains(format))
            throw new IllegalArgumentException("Supported document types: PDF, DOCX, XLSX");
        return format;
    }

    Preview extract(String name, byte[] content, String expectedSha256) {
        String format = format(name);
        if (content == null || content.length == 0) throw new IllegalArgumentException("Document is empty");
        if (content.length > MAX_FILE_BYTES)
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Document exceeds the 10 MiB extraction limit");
        String actual = AttachmentStore.sha256(content);
        if (!actual.equals(expectedSha256)) throw new IllegalArgumentException("Document SHA-256 does not match");
        if (!slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "A document is already being extracted");
        Process process = null;
        var io = Executors.newVirtualThreadPerTaskExecutor();
        boolean release = true;
        try {
            ProcessBuilder builder = new ProcessBuilder(command(format));
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            // Parser does not inherit API keys, auth tokens or JVM option injection variables.
            Map<String, String> original = new java.util.HashMap<>(builder.environment());
            builder.environment().clear();
            original.forEach((key, value) -> {
                if (List.of("SYSTEMROOT", "WINDIR", "TEMP", "TMP", "TMPDIR", "LANG", "LC_ALL")
                        .contains(key.toUpperCase(Locale.ROOT))) builder.environment().put(key, value);
            });
            process = builder.start();
            Process child = process;
            var input = io.submit(() -> {
                try (var sink = child.getOutputStream()) { sink.write(content); }
                return null;
            });
            var output = io.submit(() -> {
                try (var source = child.getInputStream()) { return source.readNBytes(MAX_RESPONSE_BYTES + 1); }
            });
            if (!child.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS))
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Document extraction exceeded its time budget");
            byte[] response = output.get(2, TimeUnit.SECONDS);
            input.get(2, TimeUnit.SECONDS);
            if (child.exitValue() != 0 || response.length > MAX_RESPONSE_BYTES || response.length == 0)
                throw new IllegalArgumentException("Document extraction failed or exceeded its resource budget");
            var reply = json.readValue(response, DocumentExtractionWorker.Reply.class);
            if (reply.error() == null || reply.text() == null || reply.text().length() > DocumentExtractionWorker.MAX_TEXT_CHARS)
                throw new IllegalArgumentException("Invalid document extraction response");
            if (!reply.error().isEmpty()) {
                throw new IllegalArgumentException(switch (reply.error()) {
                    case "ENCRYPTED" -> "Encrypted or extraction-restricted documents are not supported";
                    case "EMPTY" -> "No extractable text was found; scanned PDFs require OCR";
                    default -> "Document format is invalid or exceeds safe parsing limits";
                });
            }
            if (reply.text().isBlank()) throw new IllegalArgumentException("No extractable text was found");
            return new Preview(name, actual, format, reply.text(), reply.truncated());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Document extraction interrupted");
        } catch (IOException | ExecutionException | TimeoutException failed) {
            throw new IllegalArgumentException("Document extraction failed or exceeded its resource budget");
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
                try { release = process.waitFor(3, TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); release = !process.isAlive(); }
            }
            io.shutdownNow();
            // Fail closed if the child could not be reaped; do not create additional children.
            if (release) slots.release();
        }
    }

    private static List<String> command(String format) {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        String java = Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java").toString();
        String classpath = System.getProperty("java.class.path");
        List<String> args = new ArrayList<>(List.of(java, "-Xmx256m", "-XX:+ExitOnOutOfMemoryError",
                "-XX:ActiveProcessorCount=2", "-Djava.awt.headless=true", "-cp", classpath));
        // The packaged server uses Spring Boot's nested-jar classloader. Maven/test classpaths
        // are ordinary classpaths; both use the identical worker and parsing code.
        if (ExecvoriServer.class.getClassLoader().getClass().getName().contains("LaunchedClassLoader")) {
            args.add("org.springframework.boot.loader.launch.JarLauncher");
            args.add("document-extract-worker");
        } else args.add(DocumentExtractionWorker.class.getName());
        args.add(format);
        return List.copyOf(args);
    }
}
