package be.ayoubo.kwestd.catalog;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Loads a Steam catalog CSV in two steps: rows go to a staging table in chunks, then one statement
 * merges them into the catalog if the file passes the quality gate.
 *
 * <p>Each chunk commits together with its position, so a crashed import resumes where it stopped.
 * Runs are identified by the file's hash: importing the same file again does nothing.
 */
@Component
public class CatalogImporter {

    public record Run(UUID id, String status, long lastRecord, int staged, int rejected, Integer merged, String failure) {}

    private record Row(long record, String key, String title, LocalDate releaseDate, String developer,
                       String[] genres, String[] tags, int positive, int negative) {}

    private record Reject(long record, String reason, String raw) {}

    private static final Logger log = LoggerFactory.getLogger(CatalogImporter.class);
    private static final String SOURCE = "steam-csv";
    private static final List<String> COLUMNS = List.of("name", "release_date", "developer", "genres", "steamspy_tags", "positive_ratings", "negative_ratings");
    static final int CHUNK = 1000;
    private static final double MAX_REJECT_RATE = 0.02;
    // A file much smaller than the current catalog is more likely truncated than right.
    private static final double MIN_SIZE_RATIO = 0.8;

    private final JdbcClient jdbc;
    private final JdbcTemplate batch;
    private final TransactionTemplate tx;

    CatalogImporter(JdbcClient jdbc, JdbcTemplate batch, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.batch = batch;
        this.tx = tx;
    }

    public Run run(Path file) throws IOException {
        return run(file, Integer.MAX_VALUE);
    }

    /** maxChunks lets tests stop midway, as a crash would. */
    Run run(Path file, int maxChunks) throws IOException {
        Run run = open(sha256(file));
        if (run.status().equals("SUCCEEDED")) {
            log.info("File already imported by run {}", run.id());
            return run;
        }
        if (run.lastRecord() > 0) {
            log.info("Resuming run {} after record {}", run.id(), run.lastRecord());
        }
        if (!stage(run, file, maxChunks)) {
            return load(run.id());
        }
        return finish(load(run.id()));
    }

    private Run open(String hash) {
        return tx.execute(status -> {
            // A rejected file starts over: the thresholds or the parser may have changed since.
            jdbc.sql("delete from import_run where source = ? and file_sha256 = ? and status = 'QUALITY_FAILED'").params(SOURCE, hash).update();
            jdbc.sql("""
                    insert into import_run (id, source, file_sha256, status) values (?, ?, ?, 'STAGING')
                    on conflict (source, file_sha256) do nothing""").params(UUID.randomUUID(), SOURCE, hash).update();
            return load(jdbc.sql("select id from import_run where source = ? and file_sha256 = ?").params(SOURCE, hash).query(UUID.class).single());
        });
    }

    private Run load(UUID id) {
        return jdbc.sql("select id, status, last_record, staged, rejected, merged, failure from import_run where id = ?")
                .param(id).query(Run.class).single();
    }

    private boolean stage(Run run, Path file, int maxChunks) throws IOException {
        CSVFormat format = CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).get();
        int chunks = 0;
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8); CSVParser parser = CSVParser.parse(reader, format)) {
            if (!parser.getHeaderNames().containsAll(COLUMNS)) {
                throw new IllegalArgumentException("Missing columns, expected " + COLUMNS);
            }
            List<Row> rows = new ArrayList<>();
            List<Reject> rejects = new ArrayList<>();
            long last = 0;
            for (CSVRecord record : parser) {
                if (record.getRecordNumber() <= run.lastRecord()) {
                    continue;
                }
                last = record.getRecordNumber();
                read(record, rows, rejects);
                if (rows.size() + rejects.size() == CHUNK) {
                    save(run.id(), last, rows, rejects);
                    rows.clear();
                    rejects.clear();
                    if (++chunks == maxChunks) {
                        return false;
                    }
                }
            }
            if (!rows.isEmpty() || !rejects.isEmpty()) {
                save(run.id(), last, rows, rejects);
            }
            return true;
        }
    }

    private static void read(CSVRecord record, List<Row> rows, List<Reject> rejects) {
        String reason;
        if (!record.isConsistent()) {
            reason = "wrong number of columns";
        } else {
            String title = record.get("name").strip();
            String key = TitleKey.of(title);
            if (key.isEmpty()) {
                reason = "title has no letter or digit";
            } else {
                try {
                    int positive = Integer.parseInt(record.get("positive_ratings"));
                    int negative = Integer.parseInt(record.get("negative_ratings"));
                    if (positive >= 0 && negative >= 0) {
                        rows.add(new Row(record.getRecordNumber(), key, title, LocalDate.parse(record.get("release_date")),
                                record.get("developer").strip(), split(record.get("genres")), split(record.get("steamspy_tags")), positive, negative));
                        return;
                    }
                    reason = "negative rating count";
                } catch (NumberFormatException e) {
                    reason = "rating count is not a number";
                } catch (DateTimeParseException e) {
                    reason = "invalid release date";
                }
            }
        }
        rejects.add(new Reject(record.getRecordNumber(), reason, String.join(",", record.toList())));
    }

    private static String[] split(String list) {
        return Stream.of(list.split(";")).map(String::strip).filter(s -> !s.isEmpty()).distinct().toArray(String[]::new);
    }

    private void save(UUID run, long last, List<Row> rows, List<Reject> rejects) {
        tx.executeWithoutResult(status -> {
            batch.batchUpdate("""
                    insert into staging_game (run_id, record_no, dedup_key, title, release_date, developer, genres, tags, positive, negative)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", rows, rows.size() + 1, (statement, row) -> {
                statement.setObject(1, run);
                statement.setLong(2, row.record());
                statement.setString(3, row.key());
                statement.setString(4, row.title());
                statement.setObject(5, row.releaseDate());
                statement.setString(6, row.developer());
                statement.setArray(7, statement.getConnection().createArrayOf("text", row.genres()));
                statement.setArray(8, statement.getConnection().createArrayOf("text", row.tags()));
                statement.setInt(9, row.positive());
                statement.setInt(10, row.negative());
            });
            batch.batchUpdate("insert into import_reject (run_id, record_no, reason, raw) values (?, ?, ?, ?)", rejects, rejects.size() + 1,
                    (statement, reject) -> {
                        statement.setObject(1, run);
                        statement.setLong(2, reject.record());
                        statement.setString(3, reject.reason());
                        statement.setString(4, reject.raw());
                    });
            jdbc.sql("update import_run set last_record = ?, staged = staged + ?, rejected = rejected + ? where id = ?")
                    .params(last, rows.size(), rejects.size(), run).update();
        });
    }

    private Run finish(Run run) {
        return tx.execute(status -> {
            Optional<String> problem = qualityProblem(run);
            if (problem.isPresent()) {
                jdbc.sql("update import_run set status = 'QUALITY_FAILED', failure = ?, finished_at = now() where id = ?")
                        .params(problem.get(), run.id()).update();
                log.error("Import refused, catalog left as it was: {}", problem.get());
            } else {
                // Several entries can share a key (re-releases, homonyms): the most reviewed one wins.
                int merged = jdbc.sql("""
                        insert into game (dedup_key, title, release_date, developer, genres, tags, positive, negative)
                        select distinct on (dedup_key) dedup_key, title, release_date, developer, genres, tags, positive, negative
                        from staging_game where run_id = ?
                        order by dedup_key, positive::bigint + negative desc, record_no
                        on conflict (dedup_key) do update set
                            title = excluded.title, release_date = excluded.release_date, developer = excluded.developer,
                            genres = excluded.genres, tags = excluded.tags, positive = excluded.positive, negative = excluded.negative""")
                        .param(run.id()).update();
                // Games players added before the catalog knew them.
                jdbc.sql("""
                        update library_game l set catalog_id = g.id from game g
                        where l.catalog_id is null and g.dedup_key = l.title_key""").update();
                jdbc.sql("update import_run set status = 'SUCCEEDED', merged = ?, finished_at = now() where id = ?")
                        .params(merged, run.id()).update();
            }
            jdbc.sql("delete from staging_game where run_id = ?").param(run.id()).update();
            return load(run.id());
        });
    }

    private Optional<String> qualityProblem(Run run) {
        int total = run.staged() + run.rejected();
        if (run.staged() == 0) {
            return Optional.of("no usable row");
        }
        if (run.rejected() > total * MAX_REJECT_RATE) {
            return Optional.of("%d of %d rows rejected".formatted(run.rejected(), total));
        }
        long current = jdbc.sql("select count(*) from game").query(Long.class).single();
        if (run.staged() < current * MIN_SIZE_RATIO) {
            return Optional.of("%d rows for a catalog of %d games".formatted(run.staged(), current));
        }
        return Optional.empty();
    }

    private static String sha256(Path file) throws IOException {
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), MessageDigest.getInstance("SHA-256"))) {
            in.transferTo(java.io.OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(((DigestInputStream) in).getMessageDigest().digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
