package com.ratelimitx.gateway;

import com.ratelimitx.analytics.GatewayLogFilter;

import java.net.*;
import java.util.*;
import com.ratelimitx.route.Origins;
import com.ratelimitx.ratelimit.RateLimiter;
import org.apache.hc.client5.http.config.*;
import org.apache.hc.client5.http.impl.classic.*;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.server.mvc.config.GatewayMvcProperties;
import org.springframework.cloud.gateway.server.mvc.handler.RestClientProxyExchange;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.client.RestClient;
import org.springframework.web.servlet.function.*;
import org.springframework.web.util.UriComponentsBuilder;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;

@Configuration(proxyBeanMethods = false)
class GatewayConfiguration {
    private static final Set<String> REQUEST = Set.of("accept", "accept-language", "accept-encoding",
            "content-type", "content-encoding", "if-none-match", "if-modified-since", "range");
    private static final Set<String> RESPONSE = Set.of("content-type", "content-encoding", "content-language",
            "etag", "last-modified", "content-range", "accept-ranges", "vary", "retry-after");

    @Bean
    CloseableHttpClient upstreamClient(Origins origins, @Value("${gateway.connect-ms}") int connect,
                                       @Value("${gateway.response-ms}") int read) {
        if (connect < 1 || read < 1 || connect > 60000 || read > 60000)
            throw new IllegalArgumentException("Gateway timeouts must be 1–60000 ms");
        var pool = PoolingHttpClientConnectionManagerBuilder.create().setDnsResolver(origins)
                .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(Timeout.ofMilliseconds(connect))
                        .setSocketTimeout(Timeout.ofMilliseconds(read)).build()).build();
        return HttpClients.custom().setConnectionManager(pool).disableAutomaticRetries().disableRedirectHandling()
                .disableCookieManagement().disableContentCompression()
                .setDefaultRequestConfig(RequestConfig.custom().setConnectionRequestTimeout(Timeout.ofMilliseconds(connect))
                        .setResponseTimeout(Timeout.ofMilliseconds(read)).build()).build();
    }

    static HttpHeaders sanitize(HttpHeaders source, Set<String> allowed) {
        var names = new HashSet<>(allowed);
        for (String value : source.getOrEmpty("Connection"))
            for (String token : value.split(",")) names.remove(token.strip().toLowerCase(Locale.ROOT));
        var result = new HttpHeaders();
        for (String name : names) if (source.containsHeader(name)) result.addAll(name, source.getOrEmpty(name));
        return result;
    }

    // The MVC header view may append a default charset even for unchanged binary bytes.
    private HttpHeaders requestHeaders(jakarta.servlet.http.HttpServletRequest servlet) {
        var source = new HttpHeaders();
        for (String name : REQUEST) {
            servlet.getHeaders(name).asIterator().forEachRemaining(value -> source.add(name, value));
        }
        servlet.getHeaders("Connection").asIterator().forEachRemaining(value -> source.add("Connection", value));
        return sanitize(source, REQUEST);
    }

    @Bean
    RouterFunction<ServerResponse> gatewayRoutes(CloseableHttpClient client, GatewayMvcProperties properties,
                                                 Origins origins, RateLimiter limiter) {
        var rest = RestClient.builder().requestFactory(new HttpComponentsClientHttpRequestFactory(client)).build();
        var proxy = new RestClientProxyExchange(rest, properties);
        return route("database-routes").route(RequestPredicates.path("/gateway/**"), request -> {
            var context = (GatewayAuthenticationFilter.Context)
                    SecurityContextHolder.getContext().getAuthentication().getPrincipal();
            var route = context.route();
            var servlet = request.servletRequest();
            if (!Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD").contains(servlet.getMethod()))
                return failure(HttpStatus.METHOD_NOT_ALLOWED);
            if (servlet.getContentLengthLong() > 1048576) return failure(HttpStatus.PAYLOAD_TOO_LARGE);
            if (servlet.getContentType() != null && (servlet.getContentType().toLowerCase(Locale.ROOT).startsWith("multipart/")
                    || servlet.getContentType().toLowerCase(Locale.ROOT).startsWith("application/x-www-form-urlencoded")))
                return failure(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
            if (servlet.getHeader("Transfer-Encoding") != null) return failure(HttpStatus.LENGTH_REQUIRED);
            if (!origins.permits(route.targetUrl())) return failure(HttpStatus.BAD_GATEWAY);
            String tail = servlet.getRequestURI().substring(route.pathPrefix().length());
            URI target;
            try {
                target = UriComponentsBuilder.fromUri(URI.create(route.targetUrl()))
                        .replacePath(tail.isEmpty() ? "/" : tail).build(true).toUri();
                String query = servlet.getQueryString();
                if (query != null) {
                    // Append only the raw query to an already validated absolute URI. Never resolve client input as an origin.
                    target = URI.create(target.toASCIIString() + "?" + query);
                }
                if (target.getRawFragment() != null) return failure(HttpStatus.BAD_REQUEST);
            } catch (IllegalArgumentException invalid) {
                return failure(HttpStatus.BAD_REQUEST);
            }
            var policy = context.identity().policy();
            RateLimiter.Decision decision;
            try {
                decision = limiter.acquire(policy);
            } catch (RateLimiter.Unavailable unavailable) {
                GatewayLogFilter.stage(servlet, GatewayLogFilter.Stage.UNAVAILABLE);
                return failure(HttpStatus.SERVICE_UNAVAILABLE);
            }
            GatewayLogFilter.stage(servlet, decision.allowed() ? GatewayLogFilter.Stage.ADMITTED : GatewayLogFilter.Stage.REJECTED);
            var quota = new HttpHeaders();
            quota.set("X-RateLimit-Limit", Integer.toString(policy.burstCapacity()));
            quota.set("X-RateLimit-Remaining", Integer.toString(decision.remaining()));
            quota.set("X-RateLimit-Refill-Rate", Integer.toString(policy.refillRate()));
            if (!decision.allowed()) {
                quota.set(HttpHeaders.RETRY_AFTER, Long.toString(decision.retryAfterSeconds()));
                return failure(HttpStatus.TOO_MANY_REQUESTS, quota);
            }
            try {
                return proxy.exchange(proxy.request(request).method(request.method()).uri(target)
                        .headers(requestHeaders(servlet))
                        .responseConsumer((source, output) -> {
                            output.headers().putAll(sanitize(source.getHeaders(), RESPONSE));
                            output.headers().putAll(quota);
                        })
                        .build());
            } catch (RuntimeException failure) {
                for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                    if (cause instanceof SocketTimeoutException || cause instanceof java.util.concurrent.TimeoutException) {
                        GatewayLogFilter.stage(servlet, GatewayLogFilter.Stage.TIMEOUT);
                        return failure(HttpStatus.GATEWAY_TIMEOUT, quota);
                    }
                }
                GatewayLogFilter.stage(servlet, GatewayLogFilter.Stage.CONNECTION_FAILURE);
                return failure(HttpStatus.BAD_GATEWAY, quota);
            }
        }).build();
    }

    private ServerResponse failure(HttpStatus status) {
        return failure(status, HttpHeaders.EMPTY);
    }

    private ServerResponse failure(HttpStatus status, HttpHeaders headers) {
        return ServerResponse.status(status).headers(h -> h.putAll(headers)).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(ProblemDetail.forStatusAndDetail(status, status.getReasonPhrase()));
    }
}
