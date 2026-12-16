package com.ratelimitx.user;

import java.time.Instant;

public record UserView(long id, String name, String email, Role role, String plan, Instant createdAt) {}
