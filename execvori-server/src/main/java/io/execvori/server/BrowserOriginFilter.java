package io.execvori.server;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/** Browser authentication is not implemented; reject browser state-changing requests. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class BrowserOriginFilter implements WebFilter {
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");
    private static final byte[] REJECTION = ("{\"code\":\"BROWSER_ORIGIN_FORBIDDEN\","
            + "\"message\":\"This local server accepts state-changing requests from command-line clients only.\"}")
            .getBytes(StandardCharsets.UTF_8);

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String method = exchange.getRequest().getMethod().name();
        if (!SAFE_METHODS.contains(method)
                && exchange.getRequest().getHeaders().containsKey(HttpHeaders.ORIGIN)) {
            var response = exchange.getResponse();
            response.setStatusCode(HttpStatus.FORBIDDEN);
            response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
            return response.writeWith(Mono.just(response.bufferFactory().wrap(REJECTION)));
        }
        return chain.filter(exchange);
    }
}
