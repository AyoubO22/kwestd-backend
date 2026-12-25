package be.ayoubo.kwestd.reco;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;

import be.ayoubo.kwestd.IntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class RecommendationTest extends IntegrationTest {

    @Autowired
    private ModelService models;

    /** RPG 0-14 and Racing 0-14; dataset players stick to one of the two. */
    @BeforeEach
    void trainOnTwoTastes() {
        long[][] games = new long[2][15];
        for (int n = 0; n < 15; n++) {
            games[0][n] = game("rpg" + n, "RPG " + n);
            games[1][n] = game("racing" + n, "Racing " + n);
        }
        jdbc.sql("update game set genres = array[split_part(title, ' ', 1)]").update();
        Random random = new Random(5);
        for (int player = 0; player < 200; player++) {
            long[] taste = games[player % 2];
            for (int pick : random.ints(0, 15).distinct().limit(6).toArray()) {
                jdbc.sql("insert into training_interaction values (?, ?, 50)").params("p" + player, taste[pick]).update();
            }
        }
        models.train();
    }

    @Test
    void choosesTheStrategyFromWhatIsKnown() {
        Player ana = register("ana");
        assertThat(recommend(ana).path("strategy").asText()).isEqualTo("POPULARITY");

        own(ana, entry("Racing 1", "completed", 5, 0));
        assertThat(recommend(ana).path("strategy").asText()).isEqualTo("POPULARITY");
        assertThat(titles(ana)).doesNotContain("Racing 1");

        own(ana, entry("Racing 2", "completed", 5, 0), entry("Racing 3", "playing", 0, 900));
        JsonNode result = recommend(ana);
        assertThat(result.path("strategy").asText()).isEqualTo("COLLABORATIVE");
        assertThat(titles(ana)).hasSize(5).allMatch(t -> t.startsWith("Racing"))
                .doesNotContain("Racing 1", "Racing 2", "Racing 3");
        assertThat(result.path("games").findValuesAsText("because")).allMatch(t -> t.startsWith("Racing"));
    }

    @Test
    void dislikedGamesSayNothingAboutTasteButStayHidden() {
        Player ana = register("ana");
        own(ana, entry("RPG 1", "completed", 1, 600), entry("Racing 1", "completed", 5, 0), entry("Racing 2", "completed", 5, 0));
        assertThat(titles(ana)).allMatch(t -> t.startsWith("Racing"));
        assertThat(recommend(ana).path("games").findValuesAsText("because")).doesNotContain("RPG 1");
    }

    @Test
    void givesItsDatabaseConnectionsBack() {
        Player ana = register("ana");
        own(ana, entry("RPG 1", "completed", 5, 0), entry("RPG 2", "completed", 5, 0));
        // More calls than the pool has connections: one leak per call would empty it.
        for (int n = 0; n < 25; n++) {
            assertThat(status(ana, GET, "/api/v1/me/recommendations", null)).isEqualTo(200);
        }
    }

    @Test
    void findsGamesAndSimilarOnes() {
        Player ana = register("ana");
        // Never played by anyone, so only its genre is known.
        jdbc.sql("insert into game (dedup_key, title, genres) values ('newracer', 'New Racer!', '{Racing}')").update();
        models.train();
        JsonNode found = call(ana, GET, "/api/v1/games?query=new rac", null).getBody();
        assertThat(found.findValuesAsText("title")).containsExactly("New Racer!");
        String path = "/api/v1/games/" + found.get(0).path("game_id").asLong() + "/similar";
        assertThat(call(ana, GET, path + "?limit=5", null).getBody().findValuesAsText("title")).hasSize(5).allMatch(t -> t.startsWith("Racing"));
        assertThat(status(ana, GET, "/api/v1/games/999999999/similar", null)).isEqualTo(404);
        assertThat(call(ana, GET, "/api/v1/games?query=100%", null).getBody()).isEmpty();
    }

    @Test
    void retrainingReplacesTheServedModel() {
        long before = active();
        models.train();
        models.train();
        assertThat(active()).isGreaterThan(before);
        assertThat(jdbc.sql("select count(*) from reco_model").query(Long.class).single()).isEqualTo(2);
        Player ana = register("ana");
        own(ana, entry("RPG 1", "completed", 5, 0), entry("RPG 2", "completed", 5, 0), entry("RPG 3", "completed", 5, 0));
        assertThat(titles(ana)).allMatch(t -> t.startsWith("RPG"));
    }

    @Test
    void privateProfilesAreNotUsedForTraining() {
        Player ana = register("ana");
        own(ana, entry("RPG 1", "completed", 5, 0));
        jdbc.sql("delete from training_interaction where game_id <> (select id from game where title = 'RPG 1')").update();
        models.train();
        int whenPublic = playersOfRpg1();
        jdbc.sql("update app_user set is_public = false").update();
        models.train();
        assertThat(playersOfRpg1()).isEqualTo(whenPublic - 1);
    }

    private int playersOfRpg1() {
        return jdbc.sql("select players from game where title = 'RPG 1'").query(Integer.class).single();
    }

    private long active() {
        return jdbc.sql("select id from reco_model where active").query(Long.class).single();
    }

    @SafeVarargs
    private void own(Player player, Map<String, Object>... games) {
        assertThat(status(player, POST, "/api/v1/library/sync", Map.of("upsert", Arrays.asList(games)))).isEqualTo(204);
    }

    private JsonNode recommend(Player player) {
        return call(player, GET, "/api/v1/me/recommendations?limit=5", null).getBody();
    }

    private List<String> titles(Player player) {
        return recommend(player).path("games").findValuesAsText("title");
    }
}
