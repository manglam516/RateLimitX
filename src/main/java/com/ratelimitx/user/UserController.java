package com.ratelimitx.user;

import java.security.Principal;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1")
class UserController {
    private final UserService users;

    UserController(UserService users) {
        this.users = users;
    }

    @GetMapping("/users/me")
    UserView me(Principal principal) {
        return users.current(Long.parseLong(principal.getName()));
    }

    record Assignment(JsonNode planId) {}

    @PatchMapping("/admin/users/{id}/plan")
    UserView assign(@PathVariable long id, @RequestBody Assignment assignment) {
        var planId = assignment.planId();
        if (planId == null || !planId.isIntegralNumber() || !planId.canConvertToLong() || planId.longValue() < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return users.assignPlan(id, planId.longValue());
    }

    @GetMapping("/admin/users")
    UserService.UsersPage list(@RequestParam(defaultValue = "0") int page,
                               @RequestParam(defaultValue = "20") int size) {
        return users.list(page, size);
    }
}
