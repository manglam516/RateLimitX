package com.ratelimitx.auth;

import com.ratelimitx.user.Registration;
import com.ratelimitx.user.UserService;
import com.ratelimitx.user.UserView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {
    private final UserService users;
    private final TokenService tokens;

    AuthController(UserService users, TokenService tokens) {
        this.users = users;
        this.tokens = tokens;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    UserView register(@Valid @RequestBody Registration request) {
        return users.register(request);
    }

    record Login(@NotBlank @Email @Size(max = 254) String email, @NotBlank String password) {
        Login {
            email = Registration.normalize(email);
        }

        @Override
        public String toString() {
            return "Login[redacted]";
        }
    }

    @PostMapping("/login")
    TokenService.AccessToken login(@Valid @RequestBody Login request) {
        return tokens.login(request.email(), request.password());
    }
}
