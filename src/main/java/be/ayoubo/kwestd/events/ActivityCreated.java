package be.ayoubo.kwestd.events;

import java.time.Instant;
import java.util.UUID;

/** Payload on {@link #TOPIC}. catalogId is null when the game isn't in the catalog. */
public record ActivityCreated(UUID eventId, UUID activityId, UUID userId, Long catalogId, Instant createdAt) {

    public static final String TOPIC = "kwestd.activity-created.v1";
}
