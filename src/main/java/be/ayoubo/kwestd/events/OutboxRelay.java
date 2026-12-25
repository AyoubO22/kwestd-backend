package be.ayoubo.kwestd.events;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Moves committed events to Kafka, at least once and in order. A crash between the send and the
 * commit sends the batch again; consumers are written for that.
 */
@Component
@ConditionalOnProperty("kwestd.outbox.enabled")
public class OutboxRelay {

    private record Pending(long seq, String topic, String messageKey, String payload) {}

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int BATCH = 200;
    // One relay at a time across all instances: two would interleave and break ordering.
    private static final long LOCK = 7_031_001;

    private final JdbcClient jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate tx;
    private final Counter published;

    OutboxRelay(JdbcClient jdbc, KafkaTemplate<String, String> kafka, TransactionTemplate tx, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.tx = tx;
        this.published = metrics.counter("kwestd.outbox.published");
        Gauge.builder("kwestd.outbox.pending", this, OutboxRelay::pending).register(metrics);
    }

    @Scheduled(fixedDelay = 200)
    void run() {
        try {
            while (relayBatch() == BATCH) {
                // Drain the backlog without waiting for the next tick.
            }
        } catch (RuntimeException e) {
            log.warn("Outbox relay failed, will retry: {}", e.toString());
        }
    }

    int relayBatch() {
        Integer sent = tx.execute(status -> {
            if (!jdbc.sql("select pg_try_advisory_xact_lock(?)").param(LOCK).query(Boolean.class).single()) {
                return 0;
            }
            List<Pending> batch = jdbc.sql("""
                    select seq, topic, message_key, payload from outbox_event
                    where published_at is null order by seq limit ?""")
                    .param(BATCH).query(Pending.class).list();
            if (batch.isEmpty()) {
                return 0;
            }
            CompletableFuture<?>[] sends = batch.stream()
                    .map(e -> kafka.send(e.topic(), e.messageKey(), e.payload()))
                    .toArray(CompletableFuture[]::new);
            CompletableFuture.allOf(sends).orTimeout(30, TimeUnit.SECONDS).join();
            jdbc.sql("update outbox_event set published_at = now() where seq in (:seqs)")
                    .param("seqs", batch.stream().map(Pending::seq).toList()).update();
            return batch.size();
        });
        published.increment(sent);
        return sent;
    }

    private double pending() {
        return jdbc.sql("select count(*) from outbox_event where published_at is null").query(Long.class).single();
    }
}
