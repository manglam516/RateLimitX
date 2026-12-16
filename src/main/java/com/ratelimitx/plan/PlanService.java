package com.ratelimitx.plan;

import java.util.List;

import com.ratelimitx.ratelimit.RateLimitPolicy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
public class PlanService {
    private final PlanRepository plans;

    PlanService(PlanRepository plans) {
        this.plans = plans;
    }

    List<PlanView> list() {
        return plans.findAllByOrderById().stream().map(Plan::view).toList();
    }

    public Plan require(long id) {
        return plans.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional
    public PlanView update(long id, Integer rate, Integer capacity) {
        if ((rate == null && capacity == null) || invalid(rate) || invalid(capacity)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        var plan = plans.lockById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        plan.update(rate, capacity);
        return plan.view();
    }

    private boolean invalid(Integer value) {
        return value != null && (value <= 0 || value > RateLimitPolicy.MAX_VALUE);
    }
}
