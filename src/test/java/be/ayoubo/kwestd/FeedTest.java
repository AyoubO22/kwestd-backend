package be.ayoubo.kwestd;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.HttpMethod.DELETE;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.PATCH;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;

import java.time.Duration;
import java.util.Map;

import be.ayoubo.kwestd.events.ActivityCreated;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;

class FeedTest extends IntegrationTest {

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Test
    void activitiesReachFollowersThroughKafkaAndRedis() {
        Player ana = register("ana");
        Player bob = register("bob");
        follow(bob, "ana");
        String older = publish(ana, "Hades");
        String newer = publish(ana, "Celeste");
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(redis.opsForZSet().reverseRange("feed:" + id("bob"), 0, -1)).containsExactly(newer, older));
        // Two cached ids for a page of two: this page is served from the cache.
        assertThat(feedTitles(bob, "?limit=2")).containsExactly("Celeste", "Hades");
        assertThat(feedTitles(ana, "")).isEmpty();
    }

    @Test
    void pagesDoNotOverlap() {
        Player ana = register("ana");
        Player bob = register("bob");
        follow(bob, "ana");
        for (String title : new String[] {"A", "B", "C"}) {
            publish(ana, title);
        }
        var first = call(bob, GET, "/api/v1/feed?limit=2", null).getBody();
        assertThat(first.path("items").findValuesAsText("game_title")).containsExactly("C", "B");
        assertThat(feedTitles(bob, "?limit=2&cursor=" + first.path("next_cursor").asText())).containsExactly("A");
        assertThat(status(bob, GET, "/api/v1/feed?cursor=nonsense", null)).isEqualTo(400);
    }

    @Test
    void aStaleCacheNeverShowsHiddenActivities() {
        Player ana = register("ana");
        Player bob = register("bob");
        follow(bob, "ana");
        String activity = publish(ana, "Hades");
        redis.opsForZSet().add("feed:" + id("bob"), activity, 1);
        assertThat(feedTitles(bob, "?limit=1")).containsExactly("Hades");

        call(ana, PATCH, "/api/v1/me", Map.of("is_public", false));
        assertThat(feedTitles(bob, "?limit=1")).isEmpty();
        assertThat(status(bob, PUT, "/api/v1/activities/" + activity + "/like", null)).isEqualTo(404);
    }

    @Test
    void blockingHidesBothPlayersAndEndsFollows() {
        Player ana = register("ana");
        Player bob = register("bob");
        follow(bob, "ana");
        publish(ana, "Hades");
        assertThat(status(ana, PUT, "/api/v1/players/bob/block", null)).isEqualTo(204);
        assertThat(feedTitles(bob, "")).isEmpty();
        assertThat(status(bob, GET, "/api/v1/players/ana", null)).isEqualTo(404);
        assertThat(status(bob, PUT, "/api/v1/players/ana/follow", null)).isEqualTo(404);
        assertThat(jdbc.sql("select count(*) from follow").query(Long.class).single()).isZero();
    }

    @Test
    void likesCountOnce() {
        Player ana = register("ana");
        Player bob = register("bob");
        follow(bob, "ana");
        String path = "/api/v1/activities/" + publish(ana, "Hades") + "/like";
        call(bob, PUT, path, null);
        call(bob, PUT, path, null);
        var item = call(bob, GET, "/api/v1/feed", null).getBody().path("items").get(0);
        assertThat(item.path("likes").asInt()).isEqualTo(1);
        assertThat(item.path("liked").asBoolean()).isTrue();
        call(bob, DELETE, path, null);
        assertThat(call(bob, GET, "/api/v1/feed", null).getBody().path("items").get(0).path("likes").asInt()).isZero();
    }

    @Test
    void onlyTheAuthorDeletesAnActivity() {
        Player ana = register("ana");
        Player bob = register("bob");
        String path = "/api/v1/activities/" + publish(ana, "Hades");
        assertThat(status(bob, DELETE, path, null)).isEqualTo(404);
        assertThat(status(ana, DELETE, path, null)).isEqualTo(204);
    }

    @Test
    void anEventDeliveredTwiceCountsOnce() {
        Player ana = register("ana");
        game("hades", "Hades");
        game("celeste", "Celeste");
        publish(ana, "Hades");
        String payload = jdbc.sql("select payload from outbox_event").query(String.class).single();
        kafka.send(ActivityCreated.TOPIC, id("ana"), payload).join();
        kafka.send(ActivityCreated.TOPIC, id("ana"), payload).join();
        // Same key, same partition: once this one is counted, the duplicates before it were handled.
        publish(ana, "Celeste");
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            var trending = call(ana, GET, "/api/v1/games/trending", null).getBody();
            assertThat(trending.findValuesAsText("title")).containsExactlyInAnyOrder("Hades", "Celeste");
            assertThat(trending.findValuesAsText("events")).containsOnly("1");
        });
    }

    @Test
    void anUnreadableMessageDoesNotBlockTheOnesBehindIt() {
        Player ana = register("ana");
        game("hades", "Hades");
        kafka.send(ActivityCreated.TOPIC, id("ana"), "{broken").join();
        publish(ana, "Hades");
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(call(ana, GET, "/api/v1/games/trending", null).getBody()).hasSize(1));
    }

    @Test
    void refusesInvalidActivities() {
        Player ana = register("ana");
        assertThat(status(ana, POST, "/api/v1/activities", Map.of("kind", "hacked", "game_title", "Hades"))).isEqualTo(400);
        assertThat(status(ana, POST, "/api/v1/activities", Map.of("kind", "rated", "game_title", "Hades", "rating", 4.7))).isEqualTo(400);
        assertThat(status(ana, PUT, "/api/v1/players/ana/follow", null)).isEqualTo(400);
    }

    private void follow(Player player, String other) {
        assertThat(status(player, PUT, "/api/v1/players/" + other + "/follow", null)).isEqualTo(204);
    }

    private String id(String username) {
        return jdbc.sql("select id::text from app_user where username = ?").param(username).query(String.class).single();
    }
}
