package com.ratelimitx.analytics;

import java.security.Principal;
import org.springframework.web.bind.annotation.*;
import static com.ratelimitx.analytics.AnalyticsService.*;

@RestController
@RequestMapping("/api/v1")
class AnalyticsController {
    private final AnalyticsService analytics;

    AnalyticsController(AnalyticsService analytics) {
        this.analytics = analytics;
    }

    @GetMapping("/analytics/summary")
    Summary summary(Principal owner, @RequestParam(required = false) String from,
                    @RequestParam(required = false) String to) {
        return analytics.summary(Long.parseLong(owner.getName()), Range.parse(from, to));
    }

    @GetMapping("/analytics/usage")
    Usage usage(Principal owner, @RequestParam(required = false) String from,
                @RequestParam(required = false) String to, @RequestParam(defaultValue = "hour") String interval) {
        return analytics.usage(Long.parseLong(owner.getName()), Range.parse(from, to), interval);
    }

    @GetMapping("/admin/analytics/summary")
    Summary systemSummary(@RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        return analytics.summary(null, Range.parse(from, to));
    }

    @GetMapping("/admin/analytics/usage")
    Usage systemUsage(@RequestParam(required = false) String from, @RequestParam(required = false) String to,
                      @RequestParam(defaultValue = "hour") String interval) {
        return analytics.usage(null, Range.parse(from, to), interval);
    }
}
