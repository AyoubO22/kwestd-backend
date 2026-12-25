package be.ayoubo.kwestd.config;

import be.ayoubo.kwestd.events.ActivityCreated;
import com.fasterxml.jackson.core.JsonProcessingException;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
class MessagingConfig {

    private static final int PARTITIONS = 3;

    @Bean
    NewTopic activityCreated() {
        return TopicBuilder.name(ActivityCreated.TOPIC).partitions(PARTITIONS).replicas(1).build();
    }

    @Bean
    NewTopic activityCreatedDeadLetters() {
        return TopicBuilder.name(ActivityCreated.TOPIC + "-dlt").partitions(PARTITIONS).replicas(1).build();
    }

    /** Transient failures are retried for about 30 s; unreadable messages go straight to the dead-letter topic. */
    @Bean
    DefaultErrorHandler kafkaErrors(KafkaTemplate<String, String> kafka) {
        var backOff = new ExponentialBackOffWithMaxRetries(5);
        backOff.setInitialInterval(1_000);
        backOff.setMultiplier(2);
        var handler = new DefaultErrorHandler(new DeadLetterPublishingRecoverer(kafka), backOff);
        handler.addNotRetryableExceptions(JsonProcessingException.class);
        return handler;
    }
}
