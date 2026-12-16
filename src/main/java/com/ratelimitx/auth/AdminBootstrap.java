package com.ratelimitx.auth;

import com.ratelimitx.user.Registration;
import com.ratelimitx.user.UserService;
import jakarta.validation.Validator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "auth.bootstrap.enabled", havingValue = "true")
public class AdminBootstrap implements SmartInitializingSingleton {
    private final UserService users;
    private final Registration admin;

    public AdminBootstrap(UserService users, Validator validator,
                          @Value("${auth.bootstrap.name}") String name,
                          @Value("${auth.bootstrap.email}") String email,
                          @Value("${auth.bootstrap.password}") String password) {
        this.users = users;
        this.admin = new Registration(name, email, password);
        if (!validator.validate(admin).isEmpty()) {
            throw new IllegalArgumentException("Invalid administrator bootstrap configuration");
        }
    }

    @Override
    public void afterSingletonsInstantiated() {
        users.bootstrap(admin);
    }
}
