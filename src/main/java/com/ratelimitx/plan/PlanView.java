package com.ratelimitx.plan;

record PlanView(long id, String name, int refillRate, int burstCapacity) {}
