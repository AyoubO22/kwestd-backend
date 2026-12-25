package be.ayoubo.kwestd.reco;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.DoubleStream;
import java.util.stream.LongStream;

import be.ayoubo.kwestd.reco.Als.Params;
import be.ayoubo.kwestd.reco.Evaluator.Result;
import be.ayoubo.kwestd.reco.Evaluator.Split;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The offline side of recommendations: evaluate the models, train and publish the one served. */
@Service
public class ModelService {

    private record GameText(long id, Set<String> tokens) {}

    private static final Logger log = LoggerFactory.getLogger(ModelService.class);
    private static final int MIN_PLAYERS = 5;
    private static final int MIN_GAMES = 5;
    private static final long SEED = 42;
    /** Chosen by {@link #evaluate()} on the validation split. The rank is fixed by the vector(32) column. */
    static final Params PARAMS = new Params(32, 500, 50, 12, SEED);

    private final JdbcClient jdbc;
    private final JdbcTemplate batch;
    private final TrainingData data;

    ModelService(JdbcClient jdbc, JdbcTemplate batch, TrainingData data) {
        this.jdbc = jdbc;
        this.batch = batch;
        this.data = data;
    }

    /** Tunes on a validation split carved out of the training part, then opens the test split once. */
    public String evaluate() {
        TrainingData.Matrix matrix = data.load(MIN_PLAYERS);
        Split test = Evaluator.split(matrix.interactions(), MIN_GAMES, 0.2, SEED);
        Split validation = Evaluator.split(test.train(), MIN_GAMES, 0.2, SEED + 1);

        StringBuilder report = new StringBuilder("players=%d games=%d plays=%d evaluated=%d%n%nValidation, ALS rank %d%n".formatted(
                matrix.interactions().userCount(), matrix.interactions().itemCount(),
                Arrays.stream(matrix.interactions().items()).mapToInt(i -> i.length).sum(),
                Arrays.stream(test.hidden()).filter(h -> h.length > 0).count(), PARAMS.rank()));
        Params best = PARAMS;
        double bestScore = -1;
        for (double lambda : new double[] {50, 200, 500, 1000}) {
            for (double alpha : new double[] {1, 5, 20, 50, 100}) {
                Params params = new Params(PARAMS.rank(), lambda, alpha, PARAMS.iterations(), SEED);
                double score = Evaluator.evaluate(validation, Evaluator.als(Als.fit(validation.train(), params))).meanNdcg();
                report.append(String.format(Locale.ROOT, "  lambda=%-6s alpha=%-5s NDCG@10=%.4f%n", lambda, alpha, score));
                if (score > bestScore) {
                    bestScore = score;
                    best = params;
                }
            }
        }

        Map<Long, double[]> embeddings = embeddings();
        double[][] content = LongStream.of(matrix.gameIds()).mapToObj(embeddings::get).toArray(double[][]::new);
        Result popularity = Evaluator.evaluate(test, Evaluator.popularity(test.train()));
        Result neighbours = Evaluator.evaluate(test, Evaluator.neighbours(test.train()));
        Als.Model model = Als.fit(test.train(), best);
        Result als = Evaluator.evaluate(test, Evaluator.als(model));
        report.append(String.format(Locale.ROOT, "%nTest, ALS with lambda=%s alpha=%s%n", best.lambda(), best.alpha()));
        report.append(line("popularity", popularity));
        report.append(line("content", Evaluator.evaluate(test, Evaluator.content(content))));
        report.append(line("item neighbours", neighbours));
        report.append(line("ALS", als));
        report.append(difference("ALS - popularity", als, popularity));
        report.append(difference("ALS - neighbours", als, neighbours));

        // Trained on the validation split: this decides when the served strategy changes.
        Als.Model early = Als.fit(validation.train(), best);
        report.append("%nValidation NDCG@10 when only n games are known%n".formatted());
        for (int n = 1; n <= 3; n++) {
            Split cold = Evaluator.keepOnly(validation, n);
            report.append(String.format(Locale.ROOT, "  n=%d popularity=%.4f content=%.4f ALS=%.4f%n", n,
                    Evaluator.evaluate(cold, Evaluator.popularity(validation.train())).meanNdcg(),
                    Evaluator.evaluate(cold, Evaluator.content(content)).meanNdcg(),
                    Evaluator.evaluate(cold, Evaluator.als(early)).meanNdcg()));
        }
        if (!best.equals(PARAMS)) {
            report.append("%nThe served model uses %s: update ModelService.PARAMS to %s%n".formatted(PARAMS, best));
        }
        return report.toString();
    }

    private static String line(String name, Result r) {
        return String.format(Locale.ROOT, "  %-16s NDCG@10=%.4f Recall@10=%.4f coverage=%.1f%%%n", name, r.meanNdcg(), r.meanRecall(), r.coverage() * 100);
    }

    private static String difference(String name, Result a, Result b) {
        double[] interval = Evaluator.interval(a.ndcg(), b.ndcg(), SEED);
        return String.format(Locale.ROOT, "  %-16s NDCG@10 %+.4f, 95%% interval [%+.4f, %+.4f]%n", name, a.meanNdcg() - b.meanNdcg(), interval[0], interval[1]);
    }

    /** Trains on everything and switches readers to the new model in one commit. */
    @Transactional
    public void train() {
        TrainingData.Matrix matrix = data.load(MIN_PLAYERS);
        if (matrix.gameIds().length == 0) {
            throw new IllegalStateException("No play history to train on: run import-interactions first");
        }
        Als.Model model = Als.fit(matrix.interactions(), PARAMS);
        jdbc.sql("update reco_model set active = false where active").update();
        long id = jdbc.sql("insert into reco_model (rank, lambda, alpha, gram, active) values (?, ?, ?, ?, true) returning id")
                .params(PARAMS.rank(), PARAMS.lambda(), PARAMS.alpha(), DoubleStream.of(model.gram()).boxed().toArray(Double[]::new))
                .query(Long.class).single();
        List<Object[]> factors = new ArrayList<>();
        for (int i = 0; i < matrix.gameIds().length; i++) {
            factors.add(new Object[] {id, matrix.gameIds()[i], Vectors.write(model.itemFactors()[i])});
        }
        batch.batchUpdate("insert into game_factor (model_id, game_id, factor) values (?, ?, ?::vector)", factors);

        List<Object[]> embeddings = new ArrayList<>();
        embeddings().forEach((game, vector) -> embeddings.add(new Object[] {game, Vectors.write(vector)}));
        batch.batchUpdate("""
                insert into game_embedding (game_id, embedding) values (?, ?::vector)
                on conflict (game_id) do update set embedding = excluded.embedding""", embeddings);

        int[] players = matrix.interactions().playersPerItem();
        List<Object[]> counts = new ArrayList<>();
        for (int i = 0; i < players.length; i++) {
            counts.add(new Object[] {players[i], matrix.gameIds()[i]});
        }
        jdbc.sql("update game set players = 0 where players > 0").update();
        batch.batchUpdate("update game set players = ? where id = ?", counts);
        // The previous model stays for the requests that started with it.
        jdbc.sql("delete from reco_model where id < (select max(id) from reco_model where id < ?)").param(id).update();
        log.info("Model {} trained on {} players and {} games", id, matrix.interactions().userCount(), matrix.gameIds().length);
    }

    private Map<Long, double[]> embeddings() {
        List<GameText> games = jdbc.sql("select id, genres, tags, developer from game order by id")
                .query((rs, n) -> new GameText(rs.getLong("id"), ContentEmbedder.tokens((String[]) rs.getArray("genres").getArray(),
                        (String[]) rs.getArray("tags").getArray(), rs.getString("developer")))).list();
        double[][] vectors = ContentEmbedder.embed(games.stream().map(GameText::tokens).toList());
        Map<Long, double[]> byGame = new HashMap<>();
        for (int i = 0; i < vectors.length; i++) {
            byGame.put(games.get(i).id(), vectors[i]);
        }
        return byGame;
    }
}
