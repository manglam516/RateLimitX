package com.ratelimitx.plan;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "plans")
public class Plan {
    @Id
    private Long id;
    private String name;

    protected Plan() {}

    public String getName() {
        return name;
    }
}
