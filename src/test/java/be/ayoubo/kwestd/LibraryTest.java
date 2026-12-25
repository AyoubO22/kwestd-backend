package be.ayoubo.kwestd;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.PATCH;
import static org.springframework.http.HttpMethod.POST;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class LibraryTest extends IntegrationTest {

    @Test
    void syncIsIdempotentAndUpdates() {
        Player ana = register("ana");
        long hades = game("hades", "Hades");
        var change = Map.of("upsert", List.of(entry("Hades™", "playing", 0, 60), entry("Celeste", "completed", 4.5, 0)));
        assertThat(sync(ana, change)).isEqualTo(204);
        assertThat(sync(ana, change)).isEqualTo(204);
        assertThat(titles(ana, "ana")).containsExactlyInAnyOrder("Hades™", "Celeste");
        assertThat(jdbc.sql("select catalog_id from library_game where title = 'Hades™'").query(Long.class).single()).isEqualTo(hades);

        sync(ana, Map.of("upsert", List.of(entry("Hades™", "platinum", 5, 6000)), "remove", List.of(entry("Celeste", "none", 0, 0).get("game_id"))));
        var games = call(ana, GET, "/api/v1/players/ana/library", null).getBody().path("games");
        assertThat(games).hasSize(1);
        assertThat(games.get(0).path("status").asText()).isEqualTo("platinum");

        sync(ana, Map.of("removeAll", true));
        assertThat(titles(ana, "ana")).isEmpty();
    }

    @Test
    void acceptsWhatTheAppSends() {
        Player ana = register("ana");
        Map<String, Object> game = new HashMap<>(entry("Hollow Knight", "completed", 4.5, 1800));
        game.putAll(Map.of("user_id", "ignored", "rawg_id", 9767, "platform", "Switch", "release_year", "2017", "genres", List.of("Action", "Indie"),
                "cover_url", "https://media.rawg.io/media/games/x.jpg", "is_spoiler", false, "completion", 100, "is_favorite", true));
        game.put("completed_at", "2026-01-31T10:00:00Z");
        assertThat(sync(ana, Map.of("upsert", List.of(game), "remove", List.of(), "removeAll", false))).isEqualTo(204);
        var saved = call(ana, GET, "/api/v1/players/ana/library", null).getBody().path("games").get(0);
        assertThat(saved.path("genres")).hasSize(2);
        assertThat(saved.path("completed_at").asText()).startsWith("2026-01-31T10:00:00");
        assertThat(saved.path("rawg_id").asInt()).isEqualTo(9767);
    }

    @Test
    void refusesTheWholeBatchWhenOneGameIsInvalid() {
        Player ana = register("ana");
        assertThat(sync(ana, Map.of("upsert", List.of(entry("Hades", "playing", 0, 0), entry("Celeste", "playing", 3.3, 0))))).isEqualTo(400);
        Map<String, Object> tracker = new HashMap<>(entry("Celeste", "playing", 3, 0));
        tracker.put("cover_url", "https://evil.example/rawg.io/pixel.png");
        assertThat(sync(ana, Map.of("upsert", List.of(tracker)))).isEqualTo(400);
        assertThat(titles(ana, "ana")).isEmpty();
    }

    @Test
    void pagesThroughALibrary() {
        Player ana = register("ana");
        sync(ana, Map.of("upsert", List.of(entry("A", "none", 0, 0), entry("B", "none", 0, 0), entry("C", "none", 0, 0))));
        var first = call(ana, GET, "/api/v1/players/ana/library?limit=2", null).getBody();
        var second = call(ana, GET, "/api/v1/players/ana/library?limit=2&cursor=" + first.path("next_cursor").asText(), null).getBody();
        assertThat(first.path("games")).hasSize(2);
        assertThat(second.path("games")).hasSize(1);
        assertThat(second.path("next_cursor").isNull()).isTrue();
    }

    @Test
    void hidesPrivateLibraries() {
        Player ana = register("ana");
        Player bob = register("bob");
        sync(ana, Map.of("upsert", List.of(entry("Hades", "playing", 0, 0))));
        assertThat(titles(bob, "ana")).containsExactly("Hades");
        call(ana, PATCH, "/api/v1/me", Map.of("is_public", false));
        assertThat(status(bob, GET, "/api/v1/players/ana/library", null)).isEqualTo(404);
        assertThat(titles(ana, "ana")).containsExactly("Hades");
    }

    private int sync(Player player, Object change) {
        return status(player, POST, "/api/v1/library/sync", change);
    }

    private List<String> titles(Player reader, String owner) {
        return call(reader, GET, "/api/v1/players/" + owner + "/library", null).getBody().path("games").findValuesAsText("title");
    }
}
