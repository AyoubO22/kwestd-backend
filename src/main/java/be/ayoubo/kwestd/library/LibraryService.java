package be.ayoubo.kwestd.library;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import be.ayoubo.kwestd.catalog.TitleKey;
import be.ayoubo.kwestd.common.ApiException;
import be.ayoubo.kwestd.social.SocialService;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LibraryService {

    /** Field names and limits follow what the iOS app already sends. */
    public record Game(
            @NotNull UUID gameId,
            Integer rawgId,
            @NotBlank @Size(max = 200) String title,
            @Size(max = 60) String platform,
            @Size(max = 10) String releaseYear,
            // Other players' phones load this picture: only from the game databases the app uses.
            @Size(max = 2048) @Pattern(regexp = "^https://([a-z0-9-]+\\.)*(rawg\\.io|igdb\\.com|steamstatic\\.com|steampowered\\.com|playstation\\.com|playstation\\.net)/.*$") String coverUrl,
            @Size(max = 30) List<@NotBlank @Size(max = 60) String> genres,
            @NotNull @Pattern(regexp = "none|wantToPlay|playing|completed|shelved|platinum") String status,
            @DecimalMin("0") @DecimalMax("5") BigDecimal rating,
            @Size(max = 10_000) String review,
            Boolean isSpoiler,
            @PositiveOrZero Integer playMinutes,
            @Min(0) @Max(100) Integer completion,
            Boolean isFavorite,
            OffsetDateTime completedAt) {

        @AssertTrue(message = "ratings go by half stars")
        boolean isRatingHalfStep() {
            return rating == null || rating.remainder(new BigDecimal("0.5")).signum() == 0;
        }
    }

    public record Page(List<Game> games, UUID nextCursor) {}

    private static final int QUOTA = 10_000;

    private final JdbcClient jdbc;
    private final NamedParameterJdbcTemplate batch;
    private final SocialService social;

    LibraryService(JdbcClient jdbc, NamedParameterJdbcTemplate batch, SocialService social) {
        this.jdbc = jdbc;
        this.batch = batch;
        this.social = social;
    }

    /** All or nothing, and safe to send twice: the phone retries after a lost connection. */
    @Transactional
    public void sync(UUID me, List<Game> upsert, List<UUID> remove, boolean removeAll) {
        // Two phones syncing at once would both pass the quota check without this lock.
        jdbc.sql("select id from app_user where id = ? for update").param(me).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("player"));
        if (removeAll) {
            jdbc.sql("delete from library_game where user_id = ?").param(me).update();
        } else if (!remove.isEmpty()) {
            jdbc.sql("delete from library_game where user_id = ? and game_id = any(?)")
                    .params(me, remove.toArray(UUID[]::new)).update();
        }
        if (upsert.isEmpty()) {
            return;
        }
        batch.batchUpdate("""
                insert into library_game (user_id, game_id, catalog_id, rawg_id, title, title_key, platform, release_year, cover_url, genres,
                                          status, rating, review, is_spoiler, play_minutes, completion, is_favorite, completed_at)
                values (:me, :gameId, (select id from game where dedup_key = :key), :rawgId, :title, :key, :platform, :releaseYear, :coverUrl,
                        :genres, :status, :rating, :review, :isSpoiler, :playMinutes, :completion, :isFavorite, :completedAt)
                on conflict (user_id, game_id) do update set
                    catalog_id = excluded.catalog_id, rawg_id = excluded.rawg_id, title = excluded.title, title_key = excluded.title_key, platform = excluded.platform,
                    release_year = excluded.release_year, cover_url = excluded.cover_url, genres = excluded.genres,
                    status = excluded.status, rating = excluded.rating, review = excluded.review, is_spoiler = excluded.is_spoiler,
                    play_minutes = excluded.play_minutes, completion = excluded.completion, is_favorite = excluded.is_favorite,
                    completed_at = excluded.completed_at, updated_at = now()""",
                upsert.stream().map(game -> row(me, game)).toArray(MapSqlParameterSource[]::new));
        long size = jdbc.sql("select count(*) from library_game where user_id = ?").param(me).query(Long.class).single();
        if (size > QUOTA) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "library is limited to " + QUOTA + " games");
        }
    }

    public Page read(UUID me, String username, UUID cursor, int limit) {
        UUID owner = social.visiblePlayer(me, username).id();
        List<Game> games = jdbc.sql("""
                select game_id, rawg_id, title, platform, release_year, cover_url, genres, status, rating, review,
                       is_spoiler, play_minutes, completion, is_favorite, completed_at
                from library_game where user_id = :owner and game_id > :cursor order by game_id limit :limit""")
                .param("owner", owner).param("cursor", Objects.requireNonNullElse(cursor, new UUID(0, 0))).param("limit", limit)
                .query((rs, n) -> new Game(rs.getObject("game_id", UUID.class), rs.getObject("rawg_id", Integer.class),
                        rs.getString("title"), rs.getString("platform"), rs.getString("release_year"), rs.getString("cover_url"),
                        List.of((String[]) rs.getArray("genres").getArray()), rs.getString("status"), rs.getBigDecimal("rating"),
                        rs.getString("review"), rs.getBoolean("is_spoiler"), rs.getInt("play_minutes"), rs.getInt("completion"),
                        rs.getBoolean("is_favorite"), rs.getObject("completed_at", OffsetDateTime.class)))
                .list();
        return new Page(games, games.size() < limit ? null : games.getLast().gameId());
    }

    private static MapSqlParameterSource row(UUID me, Game game) {
        return new MapSqlParameterSource()
                .addValue("me", me).addValue("gameId", game.gameId()).addValue("key", TitleKey.of(game.title()))
                .addValue("rawgId", game.rawgId(), java.sql.Types.INTEGER).addValue("title", game.title())
                .addValue("platform", game.platform()).addValue("releaseYear", game.releaseYear()).addValue("coverUrl", game.coverUrl())
                .addValue("genres", Objects.requireNonNullElse(game.genres(), List.<String>of()).toArray(String[]::new), java.sql.Types.ARRAY, "text")
                .addValue("status", game.status()).addValue("rating", Objects.requireNonNullElse(game.rating(), BigDecimal.ZERO))
                .addValue("review", game.review()).addValue("isSpoiler", Boolean.TRUE.equals(game.isSpoiler()))
                .addValue("playMinutes", Objects.requireNonNullElse(game.playMinutes(), 0))
                .addValue("completion", Objects.requireNonNullElse(game.completion(), 0))
                .addValue("isFavorite", Boolean.TRUE.equals(game.isFavorite()))
                .addValue("completedAt", game.completedAt(), java.sql.Types.TIMESTAMP_WITH_TIMEZONE);
    }
}
