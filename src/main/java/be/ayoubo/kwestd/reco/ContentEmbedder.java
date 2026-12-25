package be.ayoubo.kwestd.reco;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Places games by their genres, tags and developer: TF-IDF weights, then a Gaussian random projection
 * to a fixed size (Johnson-Lindenstrauss: cosine similarity is roughly kept). It covers the games
 * nobody has played yet, which collaborative filtering can't. It serves "similar games"; on personal
 * recommendations it lost to plain popularity (see ModelService.evaluate).
 */
final class ContentEmbedder {

    static final int SIZE = 64;

    private ContentEmbedder() {}

    static double[][] embed(List<Set<String>> games) {
        Map<String, Integer> frequency = new HashMap<>();
        games.forEach(tokens -> tokens.forEach(t -> frequency.merge(t, 1, Integer::sum)));
        Map<String, double[]> directions = new HashMap<>();
        frequency.forEach((token, count) -> {
            // Seeded by the token itself: the same tag points the same way in every run.
            Random random = new Random(token.hashCode() * 31L + token.length());
            double idf = Math.log((1.0 + games.size()) / (1.0 + count)) + 1;
            double[] direction = new double[SIZE];
            for (int k = 0; k < SIZE; k++) {
                direction[k] = idf * random.nextGaussian();
            }
            directions.put(token, direction);
        });
        return games.stream().map(tokens -> {
            double[] sum = new double[SIZE];
            tokens.forEach(t -> add(sum, directions.get(t), 1));
            return normalize(sum);
        }).toArray(double[][]::new);
    }

    static Set<String> tokens(String[] genres, String[] tags, String developer) {
        // Genres and tags share a vocabulary: "Action" as a genre and as a tag count once.
        Set<String> tokens = new HashSet<>(List.of(genres));
        tokens.addAll(List.of(tags));
        if (!developer.isBlank()) {
            tokens.add("developer:" + developer);
        }
        return tokens;
    }

    static double[] profile(double[][] played, float[] weights) {
        double[] sum = new double[SIZE];
        for (int n = 0; n < played.length; n++) {
            add(sum, played[n], weights[n]);
        }
        return normalize(sum);
    }

    private static void add(double[] sum, double[] v, double factor) {
        for (int k = 0; k < sum.length; k++) {
            sum[k] += factor * v[k];
        }
    }

    private static double[] normalize(double[] v) {
        double norm = Math.sqrt(Als.dot(v, v));
        if (norm > 0) {
            for (int k = 0; k < v.length; k++) {
                v[k] /= norm;
            }
        }
        return v;
    }
}
