package com.ratelimitx.user;

import java.util.List;

import com.ratelimitx.common.Pagination;
import com.ratelimitx.plan.PlanService;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
public class UserService implements UserDetailsService {
    private final UserRepository users;
    private final PasswordEncoder passwords;
    private final PlanService plans;

    public UserService(UserRepository users, PasswordEncoder passwords, PlanService plans) {
        this.plans = plans;
        this.users = users;
        this.passwords = passwords;
    }

    @Transactional
    public UserView register(Registration request) {
        if (!insert(request, Role.USER)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
        return users.findByEmail(request.email()).orElseThrow().view();
    }

    @Transactional
    public void bootstrap(Registration request) {
        if (!insert(request, Role.ADMIN)
                && users.findByEmail(request.email()).orElseThrow().role() != Role.ADMIN) {
            throw new IllegalStateException("Bootstrap refused an existing non-admin account");
        }
    }

    private boolean insert(Registration request, Role role) {
        return users.insert(request.name(), request.email(), passwords.encode(request.password()), role.name()) == 1;
    }

    @Override
    public UserDetails loadUserByUsername(String email) {
        var account = users.findByEmail(email).orElseThrow(() -> new UsernameNotFoundException("Invalid credentials"));
        // The provider authenticates by email, but the principal carries the stable ID.
        return User.withUsername(account.id().toString()).password(account.passwordHash())
                .roles(account.role().name()).build();
    }

    UserView current(long id) {
        return users.findById(id).orElseThrow(() -> new BadCredentialsException("Unknown subject")).view();
    }

    @Transactional
    public UserView assignPlan(long id, long planId) {
        var account = users.lockById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        account.assign(plans.require(planId));
        return account.view();
    }

    record UsersPage(List<UserView> users, int page, int size, long totalElements) {}

    UsersPage list(int page, int size) {
        var result = users.findAllBy(Pagination.byId(page, size)).map(UserAccount::view);
        return new UsersPage(result.getContent(), page, size, result.getTotalElements());
    }
}
