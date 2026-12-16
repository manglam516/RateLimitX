package com.ratelimitx.user;

import java.util.List;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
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

    public UserService(UserRepository users, PasswordEncoder passwords) {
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

    record UsersPage(List<UserView> users, int page, int size, long totalElements) {}

    UsersPage list(int page, int size) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        var result = users.findAllBy(PageRequest.of(page, size, Sort.by("id"))).map(UserAccount::view);
        return new UsersPage(result.getContent(), page, size, result.getTotalElements());
    }
}
