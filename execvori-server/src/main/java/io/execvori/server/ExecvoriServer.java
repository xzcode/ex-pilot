package io.execvori.server;

import io.execvori.control.DemoService;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/** Local M0 API. The only runtime is the deterministic, side-effect-free stub. */
@SpringBootApplication
public class ExecvoriServer {
    public static void main(String[] args) {
        SpringApplication.run(ExecvoriServer.class, args);
    }

    @Bean
    DemoService demoService() {
        return new DemoService();
    }
}
