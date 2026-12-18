package com.ratelimitx.config;

import com.ratelimitx.ratelimit.InMemoryTokenBucket;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
class RateLimitConfig {
    @Bean
    java.util.function.LongSupplier monotonicClock() {
        return System::nanoTime;
    }

    @Bean
    InMemoryTokenBucket tokenBucket(java.util.function.LongSupplier clock) {
        return new InMemoryTokenBucket(clock);
    }
}
