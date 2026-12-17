package io.execvori.server;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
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

/** Loopback CLI compatibility plus a same-origin browser capability, not multi-user authentication. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class BrowserOriginFilter implements WebFilter {
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");
    private static final String SESSION_PATH = "/api/v1/browser/session";
    private static final String TERMINAL_STYLE_PATH = "/api/v1/browser/terminal-style";
    private static final String CLIENT = "X-Execvori-Browser";
    private static final String TOKEN = "X-Execvori-Token";
    private final String terminalStyleNonce = createToken();
    private final String CSP = "default-src 'self'; script-src 'self'; style-src 'self' 'nonce-" + terminalStyleNonce + "'; "
            + "img-src 'self' data:; connect-src 'self'; object-src 'none'; base-uri 'none'; "
            + "frame-ancestors 'none'; form-action 'self'";
    private final String token = createToken();

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        var request = exchange.getRequest();
        var headers = request.getHeaders();
        var responseHeaders = exchange.getResponse().getHeaders();
        responseHeaders.set("X-Content-Type-Options", "nosniff");
        responseHeaders.set("X-Frame-Options", "DENY");
        responseHeaders.set("Content-Security-Policy", CSP);
        responseHeaders.set("Referrer-Policy", "no-referrer");
        responseHeaders.setCacheControl("no-store");

        String host = single(headers, HttpHeaders.HOST);
        if (!localHost(host, request.getLocalAddress())) {
            return reject(exchange, "LOCAL_HOST_REQUIRED", "The local API requires a matching loopback Host.");
        }
        String origin = single(headers, HttpHeaders.ORIGIN);
        String site = single(headers, "Sec-Fetch-Site");
        boolean sameOrigin = origin != null && origin.equals("http://" + host.toLowerCase(Locale.ROOT));
        if ((headers.containsKey(HttpHeaders.ORIGIN) && !sameOrigin)
                || (headers.containsKey("Sec-Fetch-Site") && !"same-origin".equals(site) && !"none".equals(site))) {
            return forbidden(exchange);
        }

        boolean browser = headers.containsKey(HttpHeaders.ORIGIN)
                || headers.containsKey("Sec-Fetch-Site") || headers.containsKey(CLIENT) || headers.containsKey(TOKEN);
        String method = request.getMethod().name();
        if (TERMINAL_STYLE_PATH.equals(request.getURI().getRawPath())) {
            if (!"GET".equals(method) || !"same-origin".equals(site) || !"1".equals(single(headers, CLIENT))) return forbidden(exchange);
            // Separate from the write capability. The trusted xterm renderer uses it only
            // for its runtime-generated stylesheet nodes; arbitrary inline styles remain blocked.
            return json(exchange, HttpStatus.OK, "{\"nonce\":\"" + terminalStyleNonce + "\"}");
        }
        if (SESSION_PATH.equals(request.getURI().getRawPath())) {
            if (!"GET".equals(method) || !"same-origin".equals(site) || !"1".equals(single(headers, CLIENT))) {
                return forbidden(exchange);
            }
            return json(exchange, HttpStatus.OK, "{\"token\":\"" + token + "\"}");
        }
        if (!SAFE_METHODS.contains(method) && browser) {
            String supplied = single(headers, TOKEN);
            if (!sameOrigin || !"same-origin".equals(site) || !"1".equals(single(headers, CLIENT))
                    || supplied == null || supplied.length() != token.length()
                    || !MessageDigest.isEqual(token.getBytes(StandardCharsets.US_ASCII),
                            supplied.getBytes(StandardCharsets.UTF_8))) {
                return forbidden(exchange);
            }
        }
        return chain.filter(exchange);
    }

    private static String single(HttpHeaders headers, String name) {
        var values = headers.get(name);
        return values != null && values.size() == 1 ? values.getFirst() : null;
    }

    static boolean localHost(String raw, InetSocketAddress local) {
        if (raw == null || local == null || local.getAddress() == null || !local.getAddress().isLoopbackAddress()) {
            return false;
        }
        String host = raw.toLowerCase(Locale.ROOT);
        for (String allowed : Set.of("localhost", "127.0.0.1", "[::1]", "[0:0:0:0:0:0:0:1]")) {
            if (host.equals(allowed + ":" + local.getPort()) || (local.getPort() == 80 && host.equals(allowed))) {
                return true;
            }
        }
        return false;
    }

    private static Mono<Void> forbidden(ServerWebExchange exchange) {
        return reject(exchange, "BROWSER_ORIGIN_FORBIDDEN",
                "Browser requests require the local same origin and a current browser capability for writes.");
    }

    private static Mono<Void> reject(ServerWebExchange exchange, String code, String message) {
        return json(exchange, HttpStatus.FORBIDDEN, "{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}");
    }

    private static Mono<Void> json(ServerWebExchange exchange, HttpStatus status, String body) {
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8))));
    }

    private static String createToken() {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }
}
