package be.ayoubo.kwestd;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.utility.DockerImageName;

/** The whole application against real Postgres, Kafka and Redis, shared by every test class. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "kwestd.jwt-secret=only-for-tests-only-for-tests-only-for-tests",
        "kwestd.limits.register-per-hour=100000",
        "management.server.port=0"})
public abstract class IntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));
    @ServiceConnection
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.9.1");
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static {
        Startables.deepStart(POSTGRES, KAFKA, REDIS).join();
    }

    protected record Player(String name, String token, String refreshToken) {}

    @Autowired
    protected TestRestTemplate http;
    @Autowired
    protected JdbcClient jdbc;
    @Autowired
    protected StringRedisTemplate redis;

    @BeforeEach
    void clean() {
        jdbc.sql("truncate app_user, game, import_run, reco_model, processed_event, outbox_event cascade").update();
        redis.execute((org.springframework.data.redis.core.RedisCallback<Void>) c -> {
            c.serverCommands().flushDb();
            return null;
        });
    }

    protected Player register(String name) {
        ResponseEntity<JsonNode> response = call(null, HttpMethod.POST, "/api/v1/auth/register",
                Map.of("email", name + "@example.com", "username", name, "password", "a long password"));
        return new Player(name, response.getBody().path("access_token").asText(), response.getBody().path("refresh_token").asText());
    }

    protected ResponseEntity<JsonNode> call(Player as, HttpMethod method, String path, Object body) {
        HttpHeaders headers = new HttpHeaders();
        if (as != null) {
            headers.setBearerAuth(as.token());
        }
        return http.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    protected int status(Player as, HttpMethod method, String path, Object body) {
        return call(as, method, path, body).getStatusCode().value();
    }

    protected String publish(Player as, String title) {
        return call(as, HttpMethod.POST, "/api/v1/activities", Map.of("kind", "rated", "game_title", title, "rating", 4.5))
                .getBody().path("id").asText();
    }

    protected List<String> feedTitles(Player as, String query) {
        return call(as, HttpMethod.GET, "/api/v1/feed" + query, null).getBody().path("items").findValuesAsText("game_title");
    }

    protected long game(String key, String title) {
        return jdbc.sql("insert into game (dedup_key, title) values (?, ?) returning id").params(key, title).query(Long.class).single();
    }

    protected static Map<String, Object> entry(String title, String status, double rating, int minutes) {
        return Map.of("game_id", UUID.nameUUIDFromBytes(title.getBytes()), "title", title, "status", status, "rating", rating, "play_minutes", minutes);
    }
}
