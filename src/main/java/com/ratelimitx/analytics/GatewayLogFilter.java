package com.ratelimitx.analytics;

import java.io.IOException;
import java.time.Instant;
import java.util.Set;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(-110) // Surround Spring Security (-100), including its short-circuit responses.
public class GatewayLogFilter extends OncePerRequestFilter {
    private static final String PREFIX = GatewayLogFilter.class.getName();
    private static final Set<String> METHODS = Set.of("GET","POST","PUT","PATCH","DELETE","HEAD","OPTIONS");
    private final RequestLogger logs;

    GatewayLogFilter(RequestLogger logs) {
        this.logs = logs;
    }

    public static void matched(HttpServletRequest request, long routeId) {
        request.setAttribute(PREFIX + ".route", routeId);
    }

    public static void identified(HttpServletRequest request, long userId) {
        request.setAttribute(PREFIX + ".user", userId);
    }

    public enum Stage { ADMITTED, REJECTED, UNAVAILABLE, CONNECTION_FAILURE, TIMEOUT }

    public static void stage(HttpServletRequest request, Stage stage) {
        request.setAttribute(PREFIX + ".stage", stage);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !path.equals("/gateway") && !path.startsWith("/gateway/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        long start = System.nanoTime();
        boolean completed = false;
        try {
            chain.doFilter(request, response);
            completed = true;
        } finally {
            int status = completed || response.isCommitted() ? response.getStatus() : 500;
            String method = METHODS.contains(request.getMethod()) ? request.getMethod() : "OTHER";
            var stage = (Stage) request.getAttribute(PREFIX + ".stage");
            logs.offer(new RequestEvent((Long) request.getAttribute(PREFIX + ".user"),
                    (Long) request.getAttribute(PREFIX + ".route"), method, status,
                    (System.nanoTime() - start) / 1000, outcome(stage, status), Instant.now()));
        }
    }

    private static String outcome(Stage stage, int status) {
        return switch (stage) {
            case ADMITTED -> status >= 400 ? "UPSTREAM_ERROR" : "SUCCESS";
            case REJECTED -> "RATE_LIMITED";
            case UNAVAILABLE -> "LIMITER_UNAVAILABLE";
            case CONNECTION_FAILURE, TIMEOUT -> stage.name();
            case null -> switch (status) {
                case 401, 403 -> "AUTH_FAILURE";
                case 404 -> "ROUTE_MISS";
                default -> status >= 500 ? "GATEWAY_ERROR" : "INVALID_REQUEST";
            };
        };
    }
}
