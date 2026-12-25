package be.ayoubo.kwestd.common;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Fixed one-hour windows shared by every instance through Redis. */
@Component
public class RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);

    // INCR and EXPIRE in one script: a crash between the two would leave a counter that never resets.
    private static final RedisScript<Long> HIT = RedisScript.of("""
            local n = redis.call('INCR', KEYS[1])
            if n == 1 then redis.call('EXPIRE', KEYS[1], 3600) end
            return n
            """, Long.class);

    private final StringRedisTemplate redis;

    RateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void check(String action, Object who, int perHour) {
        Long hits;
        try {
            hits = redis.execute(HIT, List.of("limit:" + action + ":" + who));
        } catch (DataAccessException e) {
            // Losing Redis must not take the API down with it.
            log.warn("Rate limiter unavailable, letting {} through", action, e);
            return;
        }
        if (hits != null && hits > perHour) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "too many requests, try again later");
        }
    }
}
