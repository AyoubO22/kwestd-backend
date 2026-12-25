package be.ayoubo.kwestd.events;

import java.util.UUID;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class Outbox {

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    Outbox(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Must join the caller's transaction: the event exists if and only if the change does. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void add(String topic, UUID eventId, String key, Object event) {
        try {
            jdbc.sql("insert into outbox_event (event_id, topic, message_key, payload) values (?, ?, ?, ?)")
                    .params(eventId, topic, key, json.writeValueAsString(event)).update();
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Event can't be serialized", e);
        }
    }
}
