package be.ayoubo.kwestd.feed;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The most recent activity ids of each feed, as one sorted set per reader. It only speeds up the
 * first page: a missing or short list makes the reader fall back to the database.
 */
@Component
public class FeedCache {

    private static final Logger log = LoggerFactory.getLogger(FeedCache.class);
    private static final int KEPT = 200;
    private static final Duration TTL = Duration.ofHours(1);

    // ZADD on an id already there changes nothing, which makes redelivery harmless.
    private static final RedisScript<Long> PUSH = RedisScript.of("""
            for _, key in ipairs(KEYS) do
              redis.call('ZADD', key, ARGV[1], ARGV[2])
              redis.call('ZREMRANGEBYRANK', key, 0, -tonumber(ARGV[3]) - 1)
              redis.call('EXPIRE', key, ARGV[4])
            end
            return #KEYS
            """, Long.class);

    private final StringRedisTemplate redis;

    FeedCache(StringRedisTemplate redis) {
        this.redis = redis;
    }

    void push(Collection<UUID> readers, UUID activity, Instant createdAt) {
        if (!readers.isEmpty()) {
            redis.execute(PUSH, readers.stream().map(FeedCache::key).toList(), Long.toString(createdAt.toEpochMilli()),
                    activity.toString(), Integer.toString(KEPT), Long.toString(TTL.toSeconds()));
        }
    }

    List<UUID> latest(UUID reader, int count) {
        try {
            var ids = redis.opsForZSet().reverseRange(key(reader), 0, count - 1L);
            return ids == null ? List.of() : ids.stream().map(UUID::fromString).toList();
        } catch (DataAccessException e) {
            log.warn("Feed cache unavailable, reading from the database: {}", e.toString());
            return List.of();
        }
    }

    public void evictAfterCommit(UUID reader) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    redis.delete(key(reader));
                } catch (DataAccessException e) {
                    log.warn("Couldn't evict the feed of {}; it expires within {}", reader, TTL, e);
                }
            }
        });
    }

    private static String key(UUID reader) {
        return "feed:" + reader;
    }
}
