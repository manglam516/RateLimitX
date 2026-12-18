package com.ratelimitx.plan;

import java.time.Instant;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "plans")
public class Plan {
    @Id
    private Long id;
    @jakarta.persistence.Version
    private long policyRevision;
    private String name;
    private int refillRate;
    private int burstCapacity;
    private Instant updatedAt;

    protected Plan() {}

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    void update(Integer rate, Integer capacity) {
        if (rate != null) {
            refillRate = rate;
        }
        if (capacity != null) {
            burstCapacity = capacity;
        }
        updatedAt = Instant.now();
    }

    PlanView view() {
        return new PlanView(id, name, refillRate, burstCapacity);
    }
}
