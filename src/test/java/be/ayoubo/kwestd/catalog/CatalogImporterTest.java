package be.ayoubo.kwestd.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import be.ayoubo.kwestd.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;

class CatalogImporterTest extends IntegrationTest {

    private static final String HEADER = "appid,name,release_date,developer,genres,steamspy_tags,positive_ratings,negative_ratings\n";

    @Autowired
    private CatalogImporter importer;
    @TempDir
    private Path folder;

    @Test
    void resumesAfterACrashWithoutLosingOrDuplicatingRows() throws IOException {
        Path file = file(games(2500));
        var stopped = importer.run(file, 1);
        assertThat(stopped.status()).isEqualTo("STAGING");
        assertThat(stopped.lastRecord()).isEqualTo(CatalogImporter.CHUNK);
        assertThat(count()).isZero();

        var resumed = importer.run(file);
        assertThat(resumed.id()).isEqualTo(stopped.id());
        assertThat(resumed.status()).isEqualTo("SUCCEEDED");
        assertThat(resumed.staged()).isEqualTo(2500);
        assertThat(count()).isEqualTo(2500);
        assertThat(importer.run(file)).isEqualTo(resumed);
    }

    @Test
    void mergesSpellingsOfTheSameGame() throws IOException {
        importer.run(file("1,Hades™,2020-09-17,Supergiant,Action,Roguelike;Action,10,1\n2,HADES,2020-09-17,Supergiant,Action,Roguelike,500,3\n"));
        assertThat(jdbc.sql("select title from game").query(String.class).single()).isEqualTo("HADES");
    }

    @Test
    void refusesABadFileAndKeepsTheCatalog() throws IOException {
        importer.run(file(games(100)));
        var bad = importer.run(file(games(90) + "x,Broken,not-a-date,Dev,A,B,1,1\n".repeat(10)));
        assertThat(bad.status()).isEqualTo("QUALITY_FAILED");
        assertThat(bad.failure()).isEqualTo("10 of 100 rows rejected");
        assertThat(jdbc.sql("select distinct reason from import_reject").query(String.class).single()).isEqualTo("invalid release date");

        assertThat(importer.run(file(games(20))).failure()).contains("20 rows for a catalog of 100");
        assertThat(count()).isEqualTo(100);
    }

    @Test
    void linksGamesPlayersAlreadyOwned() throws IOException {
        Player ana = register("ana");
        call(ana, HttpMethod.POST, "/api/v1/library/sync", Map.of("upsert", java.util.List.of(entry("Game 7", "playing", 0, 0))));
        importer.run(file(games(10)));
        assertThat(jdbc.sql("select g.title from library_game l join game g on g.id = l.catalog_id").query(String.class).single()).isEqualTo("Game 7");
    }

    private Path file(String rows) throws IOException {
        return Files.writeString(Files.createTempFile(folder, "catalog", ".csv"), HEADER + rows);
    }

    private static String games(int count) {
        return IntStream.range(0, count).mapToObj(n -> n + ",Game " + n + ",2020-01-01,Dev,Action,Indie," + n + ",0\n").collect(Collectors.joining());
    }

    private long count() {
        return jdbc.sql("select count(*) from game").query(Long.class).single();
    }
}
