package be.ayoubo.kwestd.catalog;

import java.util.List;

import be.ayoubo.kwestd.common.ApiException;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/games")
class CatalogController {

    record GameSummary(long gameId, String title, List<String> genres) {}

    private static final RowMapper<GameSummary> SUMMARY = (rs, n) ->
            new GameSummary(rs.getLong("id"), rs.getString("title"), List.of((String[]) rs.getArray("genres").getArray()));

    private final JdbcClient jdbc;

    CatalogController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Titles starting with the query, whatever its case, accents and punctuation. */
    @GetMapping
    List<GameSummary> search(@RequestParam @NotBlank @Size(max = 200) String query, @RequestParam(defaultValue = "20") @Min(1) @Max(50) int limit) {
        // The key only holds letters and digits, so it can't carry a LIKE wildcard.
        String prefix = TitleKey.of(query);
        return prefix.isEmpty() ? List.of() : jdbc.sql("select id, title, genres from game where dedup_key like ? order by players desc, positive desc, id limit ?")
                .params(prefix + "%", limit).query(SUMMARY).list();
    }

    @GetMapping("/{id}/similar")
    List<GameSummary> similar(@PathVariable long id, @RequestParam(defaultValue = "10") @Min(1) @Max(50) int limit) {
        if (!jdbc.sql("select exists (select 1 from game where id = ?)").param(id).query(Boolean.class).single()) {
            throw ApiException.notFound("game");
        }
        // Many games share the exact same tags: among equals, the best known comes first.
        return jdbc.sql("""
                select g.id, g.title, g.genres
                from game_embedding origin join game_embedding e on e.game_id <> origin.game_id join game g on g.id = e.game_id
                where origin.game_id = ?
                order by round((e.embedding <=> origin.embedding)::numeric, 3), g.players desc, g.positive desc, g.id limit ?""")
                .params(id, limit).query(SUMMARY).list();
    }
}
