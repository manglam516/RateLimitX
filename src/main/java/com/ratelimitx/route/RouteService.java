package com.ratelimitx.route;

import java.time.Instant;
import java.util.*;
import com.ratelimitx.common.Pagination;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import static org.springframework.http.HttpStatus.*;

@Service
@Transactional(readOnly = true)
public class RouteService {
    private final RouteRepository routes;
    private final Origins origins;

    RouteService(RouteRepository routes, Origins origins) {
        this.routes = routes;
        this.origins = origins;
    }

    public Optional<RouteView> match(String path) {
        return routes.match(path).map(Route::view);
    }

    record Page(List<RouteView> items, int page, int size, long totalElements) {}

    Page list(int page, int size) {
        var result = routes.findAll(Pagination.byId(page, size));
        return new Page(result.stream().map(Route::view).toList(), page, size, result.getTotalElements());
    }

    RouteView get(long id) {
        return routes.findById(id).orElseThrow(() -> new ResponseStatusException(NOT_FOUND)).view();
    }

    private Route lock(long id) {
        return routes.findLockedById(id).orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
    }

    private String text(JsonNode field) {
        if (field == null || !field.isString()) throw new ResponseStatusException(BAD_REQUEST);
        return field.asString().strip();
    }

    @Transactional
    RouteView save(Long id, JsonNode body) {
        if (!body.isObject() || body.isEmpty() || !Set.of("name", "pathPrefix", "targetUrl", "enabled")
                .containsAll(body.propertyNames())) throw new ResponseStatusException(BAD_REQUEST);
        Route route = id == null ? new Route() : lock(id);
        if (id == null || body.has("name")) {
            route.name = text(body.get("name"));
            if (route.name.isBlank() || route.name.length() > 100 || route.name.chars().anyMatch(Character::isISOControl))
                throw new ResponseStatusException(BAD_REQUEST);
        }
        if (id == null || body.has("pathPrefix")) {
            route.pathPrefix = text(body.get("pathPrefix")).replaceFirst("/$", "");
            if (route.pathPrefix.length() > 255 || !route.pathPrefix.matches("/gateway(/[A-Za-z0-9_-]+)+"))
                throw new ResponseStatusException(BAD_REQUEST);
        }
        if (id == null || body.has("targetUrl")) route.targetUrl = text(body.get("targetUrl"));
        if (!origins.permits(route.targetUrl)) throw new ResponseStatusException(BAD_REQUEST);
        if (body.has("enabled")) {
            if (!body.get("enabled").isBoolean()) throw new ResponseStatusException(BAD_REQUEST);
            route.enabled = body.get("enabled").asBoolean();
        }
        route.updatedAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        try {
            return routes.saveAndFlush(route).view();
        } catch (DataIntegrityViolationException failure) {
            if (failure.getMostSpecificCause() instanceof java.sql.SQLException sql && "23505".equals(sql.getSQLState()))
                throw new ResponseStatusException(CONFLICT);
            throw failure;
        }
    }

    @Transactional
    void disable(long id) {
        Route route = lock(id);
        if (route.enabled) {
            route.enabled = false;
            route.updatedAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        }
    }
}
