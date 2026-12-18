package com.ratelimitx.route;

import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import static org.springframework.http.HttpStatus.*;

@RestController
@RequestMapping("/api/v1/admin/routes")
class AdminRouteController {
    private final RouteService routes;

    AdminRouteController(RouteService routes) {
        this.routes = routes;
    }

    @PostMapping
    @ResponseStatus(CREATED)
    RouteView create(@RequestBody JsonNode body) {
        return routes.save(null, body);
    }

    @GetMapping
    RouteService.Page list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return routes.list(page, size);
    }

    @GetMapping("/{id}")
    RouteView get(@PathVariable long id) {
        return routes.get(id);
    }

    @PatchMapping("/{id}")
    RouteView update(@PathVariable long id, @RequestBody JsonNode body) {
        return routes.save(id, body);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(NO_CONTENT)
    void disable(@PathVariable long id) {
        routes.disable(id);
    }
}
