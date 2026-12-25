package be.ayoubo.kwestd.feed;

import java.util.List;

import be.ayoubo.kwestd.auth.CurrentUser;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class FeedController {

    record Trending(long gameId, String title, long events) {}

    private final FeedService feed;
    private final JdbcClient jdbc;

    FeedController(FeedService feed, JdbcClient jdbc) {
        this.feed = feed;
        this.jdbc = jdbc;
    }

    @GetMapping("/feed")
    FeedService.Page feed(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) String cursor,
                          @RequestParam(defaultValue = "20") @Min(1) @Max(50) int limit) {
        return feed.read(CurrentUser.id(jwt), cursor, limit);
    }

    /** Most active games of the last seven days. */
    @GetMapping("/games/trending")
    List<Trending> trending(@RequestParam(defaultValue = "20") @Min(1) @Max(50) int limit) {
        return jdbc.sql("""
                select g.id as game_id, g.title, sum(d.events) as events
                from game_daily_activity d join game g on g.id = d.catalog_id
                where d.day > current_date - 7
                group by g.id order by events desc, g.id limit ?""")
                .param(limit).query(Trending.class).list();
    }
}
