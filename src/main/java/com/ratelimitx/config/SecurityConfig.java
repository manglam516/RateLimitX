package com.ratelimitx.config;

import java.util.List;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import com.ratelimitx.gateway.GatewayAuthenticationFilter;
import com.ratelimitx.apikey.ApiKeyAuthenticationService;
import com.ratelimitx.route.RouteService;
import org.springframework.core.annotation.Order;
import org.springframework.security.web.firewall.RequestRejectedHandler;

import com.ratelimitx.common.ApiErrors;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.*;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;

import static org.springframework.http.HttpMethod.DELETE;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.PATCH;
import static org.springframework.http.HttpMethod.POST;

@Configuration(proxyBeanMethods = false)
class SecurityConfig {
    @Bean
    PasswordEncoder passwords() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    AuthenticationManager authentication(UserDetailsService accounts, PasswordEncoder passwords) {
        var provider = new DaoAuthenticationProvider(accounts);
        provider.setPasswordEncoder(passwords);
        return new ProviderManager(provider);
    }

    @Bean
    RequestRejectedHandler rejected(ApiErrors errors) {
        return (request, response, failure) -> errors.write(response, HttpStatus.BAD_REQUEST);
    }

    @Bean
    @Order(1)
    SecurityFilterChain gateway(HttpSecurity http, RouteService routes,
                                ApiKeyAuthenticationService keys, ApiErrors errors) {
        return http.securityMatcher("/gateway/**")
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(c -> c.disable()).logout(l -> l.disable()).requestCache(c -> c.disable())
                .addFilterBefore(new GatewayAuthenticationFilter(routes, keys, errors),
                        AnonymousAuthenticationFilter.class)
                .authorizeHttpRequests(a -> a.anyRequest().hasAuthority("GATEWAY"))
                .build();
    }

    @Bean
    SecurityFilterChain management(HttpSecurity http, ApiErrors errors) {
        AuthenticationEntryPoint unauthorized = (req, res, ex) -> errors.write(res, HttpStatus.UNAUTHORIZED);
        AccessDeniedHandler forbidden = (req, res, ex) -> errors.write(res, HttpStatus.FORBIDDEN);
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt ->
                List.of(new SimpleGrantedAuthority("ROLE_" + jwt.getClaimAsString("role"))));

        return http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .logout(logout -> logout.disable())
                .csrf(csrf -> csrf.ignoringRequestMatchers("/api/v1/**"))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(POST, "/api/v1/auth/register", "/api/v1/auth/login").permitAll()
                        .requestMatchers(GET, "/actuator/health").permitAll()
                        .requestMatchers(GET, "/api/v1/users/me", "/api/v1/plans", "/api/v1/keys",
                                "/api/v1/keys/{id}").authenticated()
                        .requestMatchers(POST, "/api/v1/keys").authenticated()
                        .requestMatchers(DELETE, "/api/v1/keys/{id}").authenticated()
                        .requestMatchers(PATCH, "/api/v1/admin/plans/{id}",
                                "/api/v1/admin/users/{id}/plan").hasRole("ADMIN")
                        .requestMatchers(GET, "/api/v1/admin/routes", "/api/v1/admin/routes/{id}").hasRole("ADMIN")
                        .requestMatchers(POST, "/api/v1/admin/routes").hasRole("ADMIN")
                        .requestMatchers(PATCH, "/api/v1/admin/routes/{id}").hasRole("ADMIN")
                        .requestMatchers(DELETE, "/api/v1/admin/routes/{id}").hasRole("ADMIN")
                        .requestMatchers(GET, "/api/v1/analytics/summary", "/api/v1/analytics/usage").authenticated()
                        .requestMatchers(GET, "/api/v1/admin/analytics/summary", "/api/v1/admin/analytics/usage").hasRole("ADMIN")
                        .requestMatchers(GET, "/api/v1/admin/users").hasRole("ADMIN")
                        .anyRequest().denyAll())
                .exceptionHandling(ex -> ex.authenticationEntryPoint(unauthorized).accessDeniedHandler(forbidden))
                .oauth2ResourceServer(oauth -> oauth
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(converter))
                        .authenticationEntryPoint(unauthorized).accessDeniedHandler(forbidden))
                .build();
    }
}
