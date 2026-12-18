package com.ratelimitx.user;

import java.time.Instant;

import com.ratelimitx.plan.Plan;
import jakarta.persistence.*;

@Entity
@Table(name = "users")
public class UserAccount {
    @Id
    private Long id;
    @jakarta.persistence.Version
    private long assignmentRevision;
    private String name;
    private String email;
    private String passwordHash;
    @Enumerated(EnumType.STRING)
    private Role role;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    private Plan plan;
    private Instant createdAt;
    private Instant updatedAt;

    void assign(Plan next) {
        if (!plan.getId().equals(next.getId())) {
            plan = next;
            updatedAt = Instant.now();
        }
    }

    protected UserAccount() {}

    UserView view() {
        return new UserView(id, name, email, role, plan.getName(), createdAt);
    }

    String passwordHash() {
        return passwordHash;
    }

    Role role() {
        return role;
    }

    Long id() {
        return id;
    }
}
