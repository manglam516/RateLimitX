package com.ratelimitx.plan;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1")
class PlanController {
    private final PlanService plans;

    PlanController(PlanService plans) {
        this.plans = plans;
    }

    @GetMapping("/plans")
    List<PlanView> list() {
        return plans.list();
    }

    @PatchMapping("/admin/plans/{id}")
    PlanView update(@PathVariable long id, @RequestBody Map<String, JsonNode> changes) {
        if (!Set.of("refillRate", "burstCapacity").containsAll(changes.keySet())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return plans.update(id, integer(changes, "refillRate"), integer(changes, "burstCapacity"));
    }

    // Missing fields are unchanged. Explicit nulls, decimals and numeric strings are invalid.
    private Integer integer(Map<String, JsonNode> changes, String field) {
        if (!changes.containsKey(field)) {
            return null;
        }
        var value = changes.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return value.intValue();
    }
}
