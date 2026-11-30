package io.execvori.server;

import com.fasterxml.jackson.databind.JsonNode;
import io.execvori.control.DemoResult;
import io.execvori.control.DemoService;
import io.execvori.runtime.spi.RuntimeDescriptor;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@RestController
@RequestMapping(value = "/api/v1", produces = MediaType.APPLICATION_JSON_VALUE)
class ControlController {
    static final int MAX_PROMPT_CHARS = 16_384;
    private final DemoService demos;

    ControlController(DemoService demos) {
        this.demos = demos;
    }

    @GetMapping("/system")
    SystemInfo system() {
        String version = ExecvoriServer.class.getPackage().getImplementationVersion();
        return new SystemInfo("Execvori EX", version == null ? "0.1.0-SNAPSHOT" : version,
                "M0", "IN_MEMORY", false);
    }

    @GetMapping("/runtimes")
    List<RuntimeDescriptor> runtimes() {
        return demos.runtimes();
    }

    @PostMapping(value = "/demo/run", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<DemoResult> demo(@RequestBody DemoRequest request) {
        if (request.prompt() == null || !request.prompt().isTextual() || request.prompt().textValue().isBlank()) {
            throw new IllegalArgumentException("prompt must be a non-blank string");
        }
        String prompt = request.prompt().textValue();
        if (prompt.length() > MAX_PROMPT_CHARS) {
            throw new IllegalArgumentException("prompt must contain at most 16384 UTF-16 code units");
        }
        // The runtime boundary may block; keep it off Netty's HTTP event loop.
        return Mono.fromCallable(() -> demos.run(prompt)).subscribeOn(Schedulers.boundedElastic());
    }

    record DemoRequest(JsonNode prompt) {}

    record SystemInfo(String name, String version, String milestone, String storageMode,
                      boolean externalRuntimesAvailable) {}
}
