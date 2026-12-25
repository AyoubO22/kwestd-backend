package be.ayoubo.kwestd.feed;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;

import be.ayoubo.kwestd.common.ApiException;
import be.ayoubo.kwestd.social.SocialService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class FeedService {

    public record Item(UUID id, String username, String displayName, String kind, String gameTitle, BigDecimal rating,
                       String review, Integer minutes, OffsetDateTime createdAt, long likes, boolean liked) {}

    public record Page(List<Item> items, String nextCursor) {}

    private static final String SELECT = """
            select a.id, u.username, u.display_name, a.kind, a.game_title, a.rating, a.review, a.minutes, a.created_at,
                   (select count(*) from activity_like l where l.activity_id = a.id) as likes,
                   exists (select 1 from activity_like l where l.activity_id = a.id and l.user_id = :me) as liked
            from follow f
            join app_user u on u.id = f.followee_id
            join activity a on a.user_id = u.id
            where f.follower_id = :me and\s""" + SocialService.VISIBLE;

    private final JdbcClient jdbc;
    private final FeedCache cache;

    FeedService(JdbcClient jdbc, FeedCache cache) {
        this.jdbc = jdbc;
        this.cache = cache;
    }

    public Page read(UUID me, String cursor, int limit) {
        List<Item> items = cursor == null ? firstPage(me, limit) : after(me, cursor, limit);
        String next = items.size() < limit ? null : items.getLast().createdAt().toInstant() + "_" + items.getLast().id();
        return new Page(items, next);
    }

    private List<Item> firstPage(UUID me, int limit) {
        List<UUID> ids = cache.latest(me, limit * 2);
        if (ids.size() >= limit) {
            // The cache holds ids only. Follows, privacy and blocks are checked again here, so a
            // stale entry can never show something the reader lost access to.
            List<Item> items = jdbc.sql(SELECT + " and a.id in (:ids) order by a.created_at desc, a.id desc limit :limit")
                    .param("me", me).param("ids", ids).param("limit", limit).query(Item.class).list();
            if (items.size() == limit) {
                return items;
            }
        }
        return jdbc.sql(SELECT + " order by a.created_at desc, a.id desc limit :limit")
                .param("me", me).param("limit", limit).query(Item.class).list();
    }

    private List<Item> after(UUID me, String cursor, int limit) {
        int split = cursor.indexOf('_');
        try {
            OffsetDateTime time = Instant.parse(cursor.substring(0, Math.max(split, 0))).atOffset(ZoneOffset.UTC);
            UUID id = UUID.fromString(cursor.substring(split + 1));
            return jdbc.sql(SELECT + " and (a.created_at, a.id) < (:time, :id) order by a.created_at desc, a.id desc limit :limit")
                    .param("me", me).param("time", time).param("id", id).param("limit", limit).query(Item.class).list();
        } catch (DateTimeParseException | IllegalArgumentException e) {
            throw ApiException.badRequest("invalid cursor");
        }
    }
}
