package be.ayoubo.kwestd.reco;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Personal recommendations, computed from the library as it is now: a new player gets them as soon
 * as they sync two games, without waiting for the next training.
 */
@Service
public class RecommendationService {

    public enum Strategy { COLLABORATIVE, POPULARITY }

    /** because: the player's game that weighed most in this suggestion, when the strategy can tell. */
    public record Suggestion(long gameId, String title, List<String> genres, String because) {}

    public record Recommendations(Strategy strategy, List<Suggestion> games) {}

    private record Model(long id, double lambda, double alpha, double[] gram) {}

    private record Played(long gameId, String title, float weight, double[] factor) {}

    private record Candidate(long gameId, String title, List<String> genres, double[] factor) {}

    // Measured, see ModelService.evaluate: with a single game known, popularity still ranks better.
    private static final int MIN_FOR_COLLABORATIVE = 2;

    private final JdbcClient jdbc;
    private volatile Model cached;

    RecommendationService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Recommendations recommend(UUID me, int limit) {
        Optional<Model> model = activeModel();
        List<Played> known = model.map(m -> played(me, m.id())).orElse(List.of());
        if (known.size() >= MIN_FOR_COLLABORATIVE) {
            return new Recommendations(Strategy.COLLABORATIVE, collaborative(me, model.get(), known, limit));
        }
        return new Recommendations(Strategy.POPULARITY, popular(me, limit));
    }

    private List<Suggestion> collaborative(UUID me, Model model, List<Played> known, int limit) {
        double[][] factors = known.stream().map(Played::factor).toArray(double[][]::new);
        float[] weights = weights(known);
        double[] player = Als.foldIn(model.gram(), factors, weights, model.lambda(), model.alpha());
        Cholesky system = Als.normalMatrix(model.gram(), factors, weights, model.lambda(), model.alpha());
        // Exact scan: a few thousand vectors per model take milliseconds, and an approximate index
        // would lose results to the "not owned" filter.
        // Ranks the vectors alone, then reads the few games kept: joining first scanned the whole catalog.
        return jdbc.sql("""
                select g.id, g.title, g.genres, best.factor::text as factor
                from (select f.game_id, f.factor, f.factor <#> :player::vector as distance
                      from game_factor f
                      where f.model_id = :model
                        and not exists (select 1 from library_game l where l.user_id = :me and l.catalog_id = f.game_id)
                      order by distance, f.game_id limit :limit) best
                join game g on g.id = best.game_id order by best.distance, g.id""")
                .param("model", model.id()).param("me", me).param("player", Vectors.write(player)).param("limit", limit)
                .query((rs, n) -> new Candidate(rs.getLong("id"), rs.getString("title"),
                        List.of((String[]) rs.getArray("genres").getArray()), Vectors.read(rs.getString("factor"))))
                .list().stream().map(c -> {
                    double[] shares = Als.contributions(system, factors, weights, model.alpha(), c.factor());
                    int main = IntStream.range(0, shares.length).reduce(0, (a, b) -> shares[b] > shares[a] ? b : a);
                    return new Suggestion(c.gameId(), c.title(), c.genres(), shares[main] > 0 ? known.get(main).title() : null);
                }).toList();
    }

    private List<Suggestion> popular(UUID me, int limit) {
        return jdbc.sql("""
                select g.id, g.title, g.genres from game g
                where not exists (select 1 from library_game l where l.user_id = :me and l.catalog_id = g.id)
                order by g.players desc, g.positive desc, g.id limit :limit""")
                .param("me", me).param("limit", limit).query(SUGGESTION).list();
    }

    private static final RowMapper<Suggestion> SUGGESTION = (rs, n) ->
            new Suggestion(rs.getLong("id"), rs.getString("title"), List.of((String[]) rs.getArray("genres").getArray()), null);

    private List<Played> played(UUID me, long model) {
        Stream<Played> rows = jdbc.sql("""
                select g.id, g.title, l.status, l.rating, l.play_minutes, l.is_favorite, f.factor::text as factor
                from library_game l join game g on g.id = l.catalog_id
                join game_factor f on f.game_id = g.id and f.model_id = :model
                where l.user_id = :me order by g.id""")
                .param("me", me).param("model", model)
                .query((rs, n) -> new Played(rs.getLong("id"), rs.getString("title"),
                        Interactions.weight(PlaySignal.hours(rs.getString("status"), rs.getDouble("rating"), rs.getInt("play_minutes"), rs.getBoolean("is_favorite"))),
                        Vectors.read(rs.getString("factor"))))
                .list().stream();
        Map<Long, Played> strongest = rows.filter(p -> p.weight() > 0)
                .collect(Collectors.toMap(Played::gameId, Function.identity(), (a, b) -> a.weight() >= b.weight() ? a : b));
        return List.copyOf(strongest.values());
    }

    private Optional<Model> activeModel() {
        Optional<Long> id = jdbc.sql("select id from reco_model where active").query(Long.class).optional();
        Model current = cached;
        if (id.isEmpty() || (current != null && current.id() == id.get())) {
            return id.map(i -> current);
        }
        Optional<Model> loaded = jdbc.sql("select id, lambda, alpha, gram from reco_model where id = ?").param(id.get())
                .query((rs, n) -> new Model(rs.getLong("id"), rs.getDouble("lambda"), rs.getDouble("alpha"),
                        Arrays.stream((Double[]) rs.getArray("gram").getArray()).mapToDouble(Double::doubleValue).toArray())).optional();
        loaded.ifPresent(m -> cached = m);
        return loaded;
    }

    private static float[] weights(List<Played> games) {
        float[] weights = new float[games.size()];
        for (int n = 0; n < weights.length; n++) {
            weights[n] = games.get(n).weight();
        }
        return weights;
    }
}
