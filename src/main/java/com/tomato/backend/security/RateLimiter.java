package com.tomato.backend.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

// Counts requests per minute in Redis, so all app instances share the same limits
@Component
public class RateLimiter {

    public enum Limit { API, AUTH, SUPPORT }

    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);
    private static final long PAUSE_AFTER_ERROR_MS = 10_000;

    private static final RedisScript<Long> COUNT = RedisScript.of("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('EXPIRE', KEYS[1], 60) end
            return count
            """, Long.class);

    private final StringRedisTemplate redis;
    private final int api;
    private final int auth;
    private final int support;
    private volatile long pausedUntil;

    public RateLimiter(StringRedisTemplate redis,
                       @Value("${app.rate-limit.api-per-minute}") int api,
                       @Value("${app.rate-limit.auth-per-minute}") int auth,
                       @Value("${app.rate-limit.support-per-minute}") int support) {
        this.redis = redis;
        this.api = api;
        this.auth = auth;
        this.support = support;
    }

    // who is a user id, or an IP address for people who are not logged in
    public boolean allow(Limit limit, String who) {
        long now = System.currentTimeMillis();
        if (now < pausedUntil) {
            return true;
        }
        try {
            Long count = redis.execute(COUNT, List.of("rate:" + limit + ":" + who + ":" + now / 60_000));
            return count <= max(limit);
        } catch (RuntimeException e) {
            // Without Redis we let everyone in, and do not make each request wait for it
            pausedUntil = now + PAUSE_AFTER_ERROR_MS;
            log.warn("Rate limiting paused: {}", e.getMessage());
            return true;
        }
    }

    private int max(Limit limit) {
        return switch (limit) {
            case API -> api;
            case AUTH -> auth;
            case SUPPORT -> support;
        };
    }
}
