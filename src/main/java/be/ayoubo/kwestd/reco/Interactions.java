package be.ayoubo.kwestd.reco;

import java.util.Arrays;

/** Sparse player × game matrix, stored by row. Weights grow with play time. */
record Interactions(int itemCount, int[][] items, float[][] weights) {

    int userCount() {
        return items.length;
    }

    static float weight(double hours) {
        return (float) Math.log1p(hours);
    }

    /** The same data seen from the games' side. */
    Interactions transpose() {
        int[] counts = playersPerItem();
        int[][] users = new int[itemCount][];
        float[][] values = new float[itemCount][];
        for (int i = 0; i < itemCount; i++) {
            users[i] = new int[counts[i]];
            values[i] = new float[counts[i]];
        }
        int[] filled = new int[itemCount];
        for (int u = 0; u < items.length; u++) {
            for (int n = 0; n < items[u].length; n++) {
                int item = items[u][n];
                users[item][filled[item]] = u;
                values[item][filled[item]++] = weights[u][n];
            }
        }
        return new Interactions(items.length, users, values);
    }

    int[] playersPerItem() {
        int[] counts = new int[itemCount];
        Arrays.stream(items).flatMapToInt(Arrays::stream).forEach(i -> counts[i]++);
        return counts;
    }
}
