package be.ayoubo.kwestd.reco;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Play history from the public dataset and from Kwestd's public profiles, as one matrix. */
@Component
class TrainingData {

    record Matrix(Interactions interactions, long[] gameIds) {}

    private record Play(String player, long game, double hours) {}

    private final JdbcClient jdbc;

    TrainingData(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Games with fewer players than minPlayers carry too little signal to learn from. */
    Matrix load(int minPlayers) {
        List<Play> plays = new ArrayList<>(jdbc.sql("select user_key as player, game_id as game, hours from training_interaction order by user_key, game_id")
                .query(Play.class).list());
        // A private profile is private to the model too.
        jdbc.sql("""
                select l.user_id, l.catalog_id, l.status, l.rating, l.play_minutes, l.is_favorite
                from library_game l join app_user u on u.id = l.user_id
                where u.is_public and l.catalog_id is not null order by l.user_id, l.catalog_id""")
                .query(rs -> {
                    double hours = PlaySignal.hours(rs.getString("status"), rs.getDouble("rating"), rs.getInt("play_minutes"), rs.getBoolean("is_favorite"));
                    if (hours > 0) {
                        plays.add(new Play("kwestd:" + rs.getString("user_id"), rs.getLong("catalog_id"), hours));
                    }
                });

        // A player can have the same game twice in their library (two platforms).
        Map<String, Map<Long, Double>> byPlayer = new HashMap<>();
        plays.forEach(p -> byPlayer.computeIfAbsent(p.player(), k -> new HashMap<>()).merge(p.game(), p.hours(), Double::sum));
        Map<Long, Integer> players = new HashMap<>();
        byPlayer.values().forEach(games -> games.keySet().forEach(g -> players.merge(g, 1, Integer::sum)));

        long[] gameIds = players.entrySet().stream().filter(e -> e.getValue() >= minPlayers).mapToLong(Map.Entry::getKey).sorted().toArray();
        Map<Long, Integer> index = new HashMap<>();
        for (int i = 0; i < gameIds.length; i++) {
            index.put(gameIds[i], i);
        }
        // Sorted so that a given seed always gives the same split.
        List<Map<Long, Double>> rows = byPlayer.entrySet().stream().sorted(Map.Entry.comparingByKey()).map(Map.Entry::getValue).toList();
        List<int[]> items = new ArrayList<>();
        List<float[]> weights = new ArrayList<>();
        for (Map<Long, Double> row : rows) {
            long[] kept = row.keySet().stream().mapToLong(Long::longValue).filter(index::containsKey).sorted().toArray();
            if (kept.length == 0) {
                continue;
            }
            int[] ids = new int[kept.length];
            float[] values = new float[kept.length];
            for (int n = 0; n < kept.length; n++) {
                ids[n] = index.get(kept[n]);
                values[n] = Interactions.weight(row.get(kept[n]));
            }
            items.add(ids);
            weights.add(values);
        }
        return new Matrix(new Interactions(gameIds.length, items.toArray(int[][]::new), weights.toArray(float[][]::new)), gameIds);
    }
}
