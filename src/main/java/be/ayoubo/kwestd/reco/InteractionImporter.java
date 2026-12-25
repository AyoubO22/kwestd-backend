package be.ayoubo.kwestd.reco;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import be.ayoubo.kwestd.catalog.TitleKey;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Loads "steam-200k": player, title, "play" or "purchase", hours. Only what was played counts. */
@Component
public class InteractionImporter {

    public record Summary(int plays, int matched, int stored) {}

    private record Key(String player, long game) {}

    private final JdbcClient jdbc;
    private final JdbcTemplate batch;

    InteractionImporter(JdbcClient jdbc, JdbcTemplate batch) {
        this.jdbc = jdbc;
        this.batch = batch;
    }

    @Transactional
    public Summary run(Path file) throws IOException {
        Map<String, Long> catalog = new HashMap<>();
        jdbc.sql("select dedup_key, id from game").query(rs -> {
            catalog.put(rs.getString(1), rs.getLong(2));
        });
        Map<Key, Double> hours = new HashMap<>();
        Set<List<String>> seen = new HashSet<>();
        int plays = 0;
        int matched = 0;
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8); CSVParser parser = CSVParser.parse(reader, CSVFormat.RFC4180)) {
            for (CSVRecord record : parser) {
                // The file contains some exact duplicate lines.
                if (!record.get(2).equals("play") || !seen.add(record.toList())) {
                    continue;
                }
                plays++;
                Long game = catalog.get(TitleKey.of(record.get(1)));
                if (game != null) {
                    matched++;
                    hours.merge(new Key(record.get(0), game), Double.parseDouble(record.get(3)), Double::sum);
                }
            }
        }
        if (hours.isEmpty()) {
            throw new IllegalStateException("No play matches the catalog: run import-catalog first");
        }
        jdbc.sql("delete from training_interaction").update();
        List<Object[]> rows = new ArrayList<>();
        hours.forEach((key, value) -> rows.add(new Object[] {key.player(), key.game(), value}));
        batch.batchUpdate("insert into training_interaction (user_key, game_id, hours) values (?, ?, ?)", rows);
        return new Summary(plays, matched, rows.size());
    }
}
