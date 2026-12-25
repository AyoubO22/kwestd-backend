package be.ayoubo.kwestd.reco;

import java.util.Random;
import java.util.stream.IntStream;

/**
 * Implicit-feedback matrix factorization by alternating least squares, after Hu, Koren and Volinsky,
 * "Collaborative Filtering for Implicit Feedback Datasets" (2008).
 *
 * <p>Every player-game pair counts: 1 if played, 0 otherwise, with confidence 1 + alpha * weight. Fixing
 * one side turns the other into independent ridge regressions, solved in parallel. The Y'Y trick keeps
 * the cost proportional to the games actually played.
 */
final class Als {

    record Params(int rank, double lambda, double alpha, int iterations, long seed) {}

    /** Item factors plus what is needed to place a new player among them. */
    record Model(Params params, double[][] itemFactors, double[] gram) {

        double[] foldIn(int[] items, float[] weights) {
            double[][] played = IntStream.of(items).mapToObj(i -> itemFactors[i]).toArray(double[][]::new);
            return Als.foldIn(gram, played, weights, params.lambda(), params.alpha());
        }
    }

    private Als() {}

    static Model fit(Interactions byUser, Params p) {
        Interactions byItem = byUser.transpose();
        Random random = new Random(p.seed());
        double[][] items = new double[byUser.itemCount()][p.rank()];
        for (double[] row : items) {
            for (int k = 0; k < row.length; k++) {
                row[k] = random.nextGaussian() * 0.1;
            }
        }
        for (int n = 0; n < p.iterations(); n++) {
            double[][] users = solveAll(byUser, items, p);
            items = solveAll(byItem, users, p);
        }
        return new Model(p, items, gram(items, p.rank()));
    }

    private static double[][] solveAll(Interactions rows, double[][] fixed, Params p) {
        double[] gram = gram(fixed, p.rank());
        return IntStream.range(0, rows.userCount()).parallel().mapToObj(r -> {
            double[][] played = IntStream.of(rows.items()[r]).mapToObj(i -> fixed[i]).toArray(double[][]::new);
            return foldIn(gram, played, rows.weights()[r], p.lambda(), p.alpha());
        }).toArray(double[][]::new);
    }

    /** The factor of a player who played these games: one training step, without the training. */
    static double[] foldIn(double[] gram, double[][] played, float[] weights, double lambda, double alpha) {
        double[] rhs = new double[(int) Math.round(Math.sqrt(gram.length))];
        for (int n = 0; n < played.length; n++) {
            double confidence = 1 + alpha * weights[n];
            for (int k = 0; k < rhs.length; k++) {
                rhs[k] += confidence * played[n][k];
            }
        }
        return normalMatrix(gram, played, weights, lambda, alpha).solve(rhs);
    }

    /**
     * How much each played game adds to the score of a candidate. The shares sum to the score, so
     * "because you played X" is the model's own arithmetic.
     */
    static double[] contributions(Cholesky system, double[][] played, float[] weights, double alpha, double[] candidate) {
        double[] projected = system.solve(candidate);
        return IntStream.range(0, played.length)
                .mapToDouble(n -> (1 + alpha * weights[n]) * dot(projected, played[n])).toArray();
    }

    /** Y'Y + lambda I + the extra confidence of the played games. */
    static Cholesky normalMatrix(double[] gram, double[][] played, float[] weights, double lambda, double alpha) {
        int rank = (int) Math.round(Math.sqrt(gram.length));
        double[] a = gram.clone();
        for (int n = 0; n < played.length; n++) {
            double[] y = played[n];
            double extra = alpha * weights[n];
            for (int i = 0; i < rank; i++) {
                for (int j = 0; j <= i; j++) {
                    a[i * rank + j] += extra * y[i] * y[j];
                }
            }
        }
        for (int i = 0; i < rank; i++) {
            a[i * rank + i] += lambda;
        }
        return new Cholesky(a, rank);
    }

    static double[] gram(double[][] rows, int rank) {
        double[] gram = new double[rank * rank];
        for (double[] row : rows) {
            for (int i = 0; i < rank; i++) {
                for (int j = 0; j < rank; j++) {
                    gram[i * rank + j] += row[i] * row[j];
                }
            }
        }
        return gram;
    }

    static double dot(double[] a, double[] b) {
        double sum = 0;
        for (int k = 0; k < a.length; k++) {
            sum += a[k] * b[k];
        }
        return sum;
    }
}
