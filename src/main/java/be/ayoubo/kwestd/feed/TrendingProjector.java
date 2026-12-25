package be.ayoubo.kwestd.feed;

import java.time.ZoneOffset;

import be.ayoubo.kwestd.events.ActivityCreated;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Counts activities per game and day. A counter isn't idempotent, hence processed_event. */
@Component
class TrendingProjector {

    private static final String CONSUMER = "trending";

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    TrendingProjector(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @KafkaListener(groupId = "kwestd-trending", topics = ActivityCreated.TOPIC)
    @Transactional
    public void on(String message) throws JsonProcessingException {
        ActivityCreated event = json.readValue(message, ActivityCreated.class);
        if (event.catalogId() == null) {
            return;
        }
        int first = jdbc.sql("insert into processed_event (consumer, event_id) values (?, ?) on conflict do nothing")
                .params(CONSUMER, event.eventId()).update();
        if (first == 0) {
            return;
        }
        jdbc.sql("""
                insert into game_daily_activity (catalog_id, day, events)
                select id, ?, 1 from game where id = ?
                on conflict (day, catalog_id) do update set events = game_daily_activity.events + 1""")
                .params(event.createdAt().atOffset(ZoneOffset.UTC).toLocalDate(), event.catalogId()).update();
    }
}
