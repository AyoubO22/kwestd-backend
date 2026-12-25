package be.ayoubo.kwestd.reco;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;

/**
 * Offline ranking evaluation: hide part of each player's games, recommend from the rest, check what
 * comes back. Games already known are excluded from the ranking, as they are in production.
 */
final class Evaluator {

    static final int K = 10;

    /** Scores every game for a player described by what they played. */
    interface Scorer {
        double[] score(int[] items, float[] weights);
    }

    /** hidden[u] is empty for players with too few games to be evaluated. */
    record Split(Interactions train, int[][] hidden) {}

    record Result(double[] ndcg, double[] recall, double coverage) {

        double meanNdcg() {
            return Arrays.stream(ndcg).average().orElse(0);
        }

        double meanRecall() {
            return Arrays.stream(recall).average().orElse(0);
        }
    }

    private Evaluator() {}

    static Split split(Interactions all, int minGames, double hiddenShare, long seed) {
        Random random = new Random(seed);
        int users = all.userCount();
        int[][] items = new int[users][];
        float[][] weights = new float[users][];
        int[][] hidden = new int[users][];
        for (int u = 0; u < users; u++) {
            int size = all.items()[u].length;
            List<Integer> order = new ArrayList<>(IntStream.range(0, size).boxed().toList());
            Collections.shuffle(order, random);
            int hide = size < minGames ? 0 : Math.max(1, (int) (size * hiddenShare));
            hidden[u] = new int[hide];
            items[u] = new int[size - hide];
            weights[u] = new float[size - hide];
            for (int n = 0; n < size; n++) {
                int from = order.get(n);
                if (n < hide) {
                    hidden[u][n] = all.items()[u][from];
                } else {
                    items[u][n - hide] = all.items()[u][from];
                    weights[u][n - hide] = all.weights()[u][from];
                }
            }
        }
        return new Split(new Interactions(all.itemCount(), items, weights), hidden);
    }

    /** The same test for players of whom only a few games are known. */
    static Split keepOnly(Split split, int games) {
        Interactions train = split.train();
        int[][] items = Arrays.stream(train.items()).map(row -> Arrays.copyOf(row, Math.min(games, row.length))).toArray(int[][]::new);
        float[][] weights = Arrays.stream(train.weights()).map(row -> Arrays.copyOf(row, Math.min(games, row.length))).toArray(float[][]::new);
        return new Split(new Interactions(train.itemCount(), items, weights), split.hidden());
    }

    static Result evaluate(Split split, Scorer scorer) {
        int[] users = IntStream.range(0, split.hidden().length).filter(u -> split.hidden()[u].length > 0).toArray();
        double[] ndcg = new double[users.length];
        double[] recall = new double[users.length];
        int[][] recommended = new int[users.length][];
        IntStream.range(0, users.length).parallel().forEach(n -> {
            int[] known = split.train().items()[users[n]];
            int[] hidden = split.hidden()[users[n]];
            double[] scores = scorer.score(known, split.train().weights()[users[n]]);
            for (int item : known) {
                scores[item] = Double.NEGATIVE_INFINITY;
            }
            recommended[n] = top(scores, K);
            Set<Integer> wanted = new HashSet<>(Arrays.stream(hidden).boxed().toList());
            double gain = 0;
            double ideal = 0;
            int hits = 0;
            for (int rank = 0; rank < K; rank++) {
                double discount = 1 / (Math.log(rank + 2) / Math.log(2));
                if (wanted.contains(recommended[n][rank])) {
                    gain += discount;
                    hits++;
                }
                if (rank < hidden.length) {
                    ideal += discount;
                }
            }
            ndcg[n] = gain / ideal;
            recall[n] = (double) hits / Math.min(K, hidden.length);
        });
        long distinct = Arrays.stream(recommended).flatMapToInt(Arrays::stream).distinct().count();
        return new Result(ndcg, recall, (double) distinct / split.train().itemCount());
    }

    /** Indexes of the k best scores, best first. */
    static int[] top(double[] scores, int k) {
        int[] best = new int[k];
        Arrays.fill(best, -1);
        for (int i = 0; i < scores.length; i++) {
            if (best[k - 1] >= 0 && scores[i] <= scores[best[k - 1]]) {
                continue;
            }
            int at = k - 1;
            while (at > 0 && (best[at - 1] < 0 || scores[i] > scores[best[at - 1]])) {
                best[at] = best[at - 1];
                at--;
            }
            best[at] = i;
        }
        return best;
    }

    /** 95% bootstrap interval of the mean difference between two models on the same players. */
    static double[] interval(double[] a, double[] b, long seed) {
        Random random = new Random(seed);
        double[] means = new double[2000];
        for (int r = 0; r < means.length; r++) {
            double sum = 0;
            for (int n = 0; n < a.length; n++) {
                int pick = random.nextInt(a.length);
                sum += a[pick] - b[pick];
            }
            means[r] = sum / a.length;
        }
        Arrays.sort(means);
        return new double[] {means[50], means[1949]};
    }

    static Scorer popularity(Interactions train) {
        double[] counts = Arrays.stream(train.playersPerItem()).asDoubleStream().toArray();
        return (items, weights) -> counts.clone();
    }

    static Scorer als(Als.Model model) {
        return (items, weights) -> {
            double[] player = model.foldIn(items, weights);
            return Arrays.stream(model.itemFactors()).mapToDouble(f -> Als.dot(player, f)).toArray();
        };
    }

    static Scorer content(double[][] embeddings) {
        return (items, weights) -> {
            double[] profile = ContentEmbedder.profile(IntStream.of(items).mapToObj(i -> embeddings[i]).toArray(double[][]::new), weights);
            return Arrays.stream(embeddings).mapToDouble(e -> Als.dot(profile, e)).toArray();
        };
    }

    /** Item-based neighbours with cosine similarity: simple, and hard to beat. */
    static Scorer neighbours(Interactions train) {
        int[] counts = train.playersPerItem();
        Interactions byItem = train.transpose();
        float[][] similarity = new float[train.itemCount()][];
        IntStream.range(0, train.itemCount()).parallel().forEach(i -> {
            float[] row = new float[train.itemCount()];
            for (int player : byItem.items()[i]) {
                for (int other : train.items()[player]) {
                    row[other]++;
                }
            }
            for (int j = 0; j < row.length; j++) {
                if (row[j] > 0) {
                    row[j] /= (float) Math.sqrt((double) counts[i] * counts[j]);
                }
            }
            similarity[i] = row;
        });
        return (items, weights) -> {
            double[] scores = new double[train.itemCount()];
            for (int item : items) {
                for (int j = 0; j < scores.length; j++) {
                    scores[j] += similarity[item][j];
                }
            }
            return scores;
        };
    }
}
