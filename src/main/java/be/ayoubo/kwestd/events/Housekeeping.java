package be.ayoubo.kwestd.events;

import be.ayoubo.kwestd.auth.AuthService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty("kwestd.outbox.enabled")
class Housekeeping {

    private final JdbcClient jdbc;
    private final AuthService auth;

    Housekeeping(JdbcClient jdbc, AuthService auth) {
        this.jdbc = jdbc;
        this.auth = auth;
    }

    @Scheduled(cron = "0 17 4 * * *")
    void purge() {
        jdbc.sql("delete from outbox_event where published_at < now() - interval '7 days'").update();
        // Kept longer than Kafka's retention (7 days), or a replay could be applied twice.
        jdbc.sql("delete from processed_event where processed_at < now() - interval '30 days'").update();
        auth.deleteExpiredTokens();
        auth.deleteUnseenLinkedPlayers();
    }
}
