package com.ratelimitx.gateway;

import com.ratelimitx.analytics.GatewayLogFilter;

import java.io.IOException;
import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import com.ratelimitx.apikey.*;
import com.ratelimitx.common.ApiErrors;
import com.ratelimitx.route.*;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.security.authentication.*;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import static org.springframework.http.HttpStatus.*;

public final class GatewayAuthenticationFilter extends OncePerRequestFilter {
    public record Context(RouteView route, ApiKeyIdentity identity) {}

    private final RouteService routes;
    private final ApiKeyAuthenticationService keys;
    private final ApiErrors errors;

    public GatewayAuthenticationFilter(RouteService routes, ApiKeyAuthenticationService keys, ApiErrors errors) {
        this.routes = routes;
        this.keys = keys;
        this.errors = errors;
    }

    static boolean safe(String path) {
        return path.startsWith("/gateway/") && !path.contains("//") && !path.contains("..")
                && !path.contains("/./") && !path.endsWith("/.")
                && path.matches("[a-zA-Z0-9/_.%~-]+") && path.replace("%20", "").indexOf('%') < 0;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String path = request.getRequestURI();
        if (path.equals("/gateway")) {
            errors.write(response, NOT_FOUND);
            return;
        }
        if (!safe(path)) {
            errors.write(response, BAD_REQUEST);
            return;
        }
        try {
            var route = routes.match(path);
            if (route.isEmpty()) {
                errors.write(response, NOT_FOUND);
                return;
            }
            GatewayLogFilter.matched(request, route.get().id());
            var values = request.getHeaders("X-API-Key");
            String raw = values.hasMoreElements() ? values.nextElement() : "";
            var principal = new Context(route.get(), keys.authenticate(values.hasMoreElements() ? "" : raw));
            GatewayLogFilter.identified(request, principal.identity().policy().userId());
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(principal, null,
                            List.of(new SimpleGrantedAuthority("GATEWAY"))));
        } catch (DataAccessException | TransactionException ex) {
            errors.write(response, INTERNAL_SERVER_ERROR);
            return;
        } catch (BadCredentialsException failure) {
            errors.write(response, UNAUTHORIZED, "ApiKey");
            return;
        }
        chain.doFilter(request, response);
    }
}
