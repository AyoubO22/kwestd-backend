package be.ayoubo.kwestd.feed;

import java.util.List;
import java.util.UUID;

import be.ayoubo.kwestd.events.ActivityCreated;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Fan-out on write: a new activity is pushed to the cached feed of every follower. */
@Component
class FeedProjector {

    private static final int CHUNK = 500;

    private final JdbcClient jdbc;
    private final FeedCache cache;
    private final ObjectMapper json;

    FeedProjector(JdbcClient jdbc, FeedCache cache, ObjectMapper json) {
        this.jdbc = jdbc;
        this.cache = cache;
        this.json = json;
    }

    @KafkaListener(groupId = "kwestd-feed", topics = ActivityCreated.TOPIC)
    void on(String message) throws JsonProcessingException {
        ActivityCreated event = json.readValue(message, ActivityCreated.class);
        List<UUID> followers = jdbc.sql("select follower_id from follow where followee_id = ?")
                .param(event.userId()).query(UUID.class).list();
        for (int from = 0; from < followers.size(); from += CHUNK) {
            cache.push(followers.subList(from, Math.min(from + CHUNK, followers.size())), event.activityId(), event.createdAt());
        }
    }
}
