package be.ayoubo.kwestd.reco;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

class ModelTest {

    // Two tastes, two dimensions: a higher rank memorizes who played what.
    private static final Als.Params PARAMS = new Als.Params(2, 1, 1, 10, 1);

    /** 300 players in two groups; each plays 8 of the 20 games of their group (0-19 or 20-39). */
    private static Interactions twoTastes() {
        Random random = new Random(7);
        int[][] items = new int[300][];
        float[][] weights = new float[300][8];
        for (int u = 0; u < items.length; u++) {
            int start = u % 2 * 20;
            items[u] = random.ints(start, start + 20).distinct().limit(8).toArray();
            Arrays.fill(weights[u], 2);
        }
        return new Interactions(40, items, weights);
    }

    @Test
    void choleskySolvesTheSystem() {
        double[] x = new Cholesky(new double[] {4, 0, 2, 3}, 2).solve(new double[] {10, 8});
        assertThat(x[0]).isCloseTo(1.75, within(1e-12));
        assertThat(x[1]).isCloseTo(1.5, within(1e-12));
    }

    @Test
    void aNewPlayerGetsGamesOfTheirTaste() {
        Als.Model model = Als.fit(twoTastes(), PARAMS);
        int[] played = {21, 25, 33};
        double[] scores = Evaluator.als(model).score(played, new float[] {2, 2, 2});
        assertThat(Arrays.stream(Evaluator.top(scores, 10)).boxed()).allMatch(item -> item >= 20);
    }

    @Test
    void contributionsAddUpToTheScore() {
        Als.Model model = Als.fit(twoTastes(), PARAMS);
        double[][] played = {model.itemFactors()[1], model.itemFactors()[5], model.itemFactors()[30]};
        float[] weights = {1, 3, 0.5f};
        double[] candidate = model.itemFactors()[7];
        double score = Als.dot(Als.foldIn(model.gram(), played, weights, 1, 1), candidate);
        double[] shares = Als.contributions(Als.normalMatrix(model.gram(), played, weights, 1, 1), played, weights, 1, candidate);
        assertThat(Arrays.stream(shares).sum()).isCloseTo(score, within(1e-9));
        assertThat(shares[1]).isGreaterThan(shares[2]);
    }

    @Test
    void trainingIsReproducible() {
        assertThat(Als.fit(twoTastes(), PARAMS).itemFactors()).isDeepEqualTo(Als.fit(twoTastes(), PARAMS).itemFactors());
    }

    @Test
    void splitHidesGamesWithoutLosingAny() {
        Interactions all = twoTastes();
        Evaluator.Split split = Evaluator.split(all, 5, 0.25, 3);
        for (int u = 0; u < all.userCount(); u++) {
            int[] together = IntStream.concat(Arrays.stream(split.train().items()[u]), Arrays.stream(split.hidden()[u])).toArray();
            assertThat(split.hidden()[u]).hasSize(2);
            assertThat(together).containsExactlyInAnyOrder(all.items()[u]);
        }
    }

    @Test
    void metricsRewardAPerfectRankingOnly() {
        Interactions train = new Interactions(30, new int[][] {{0, 1}}, new float[][] {{1, 1}});
        var split = new Evaluator.Split(train, new int[][] {{2, 3}});
        // Games 0 and 1 score highest, but they are already owned.
        var perfect = Evaluator.evaluate(split, (items, weights) -> IntStream.range(0, 30).mapToDouble(i -> -i).toArray());
        var useless = Evaluator.evaluate(split, (items, weights) -> IntStream.range(0, 30).mapToDouble(i -> i).toArray());
        assertThat(perfect.meanNdcg()).isEqualTo(1);
        assertThat(perfect.meanRecall()).isEqualTo(1);
        assertThat(useless.meanNdcg()).isZero();
    }

    @Test
    void embeddingsKeepSimilarGamesClose() {
        double[][] e = ContentEmbedder.embed(List.of(Set.of("RPG", "Fantasy", "Story"), Set.of("RPG", "Fantasy", "Turn-Based"), Set.of("Racing", "Sports", "Cars")));
        assertThat(Als.dot(e[0], e[1])).isGreaterThan(Als.dot(e[0], e[2]) + 0.2);
    }

    @Test
    void onlyPositiveEntriesCount() {
        assertThat(PlaySignal.hours("wantToPlay", 0, 0, false)).isZero();
        assertThat(PlaySignal.hours("completed", 1.5, 600, false)).isZero();
        assertThat(PlaySignal.hours("shelved", 0, 600, false)).isZero();
        assertThat(PlaySignal.hours("completed", 0, 0, false)).isPositive();
        assertThat(PlaySignal.hours("playing", 0, 6000, false)).isEqualTo(100);
    }
}
