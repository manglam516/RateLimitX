package com.ratelimitx.user;

import java.security.Principal;

import org.springframework.web.bind.annotation.*;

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

    @GetMapping("/admin/users")
    UserService.UsersPage list(@RequestParam(defaultValue = "0") int page,
                               @RequestParam(defaultValue = "20") int size) {
        return users.list(page, size);
    }
}
