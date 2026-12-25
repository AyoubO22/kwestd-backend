package be.ayoubo.kwestd.social;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import be.ayoubo.kwestd.catalog.TitleKey;
import be.ayoubo.kwestd.common.ApiException;
import be.ayoubo.kwestd.events.ActivityCreated;
import be.ayoubo.kwestd.events.Outbox;
import be.ayoubo.kwestd.feed.FeedCache;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SocialService {

    public record Player(UUID id, String username, String displayName, String bio, boolean isPublic) {}

    public record NewActivity(String kind, String gameTitle, BigDecimal rating, String review, Integer minutes) {}

    /** True when :me may see the content of user u: their own, or public with no block either way. */
    public static final String VISIBLE = """
            (u.id = :me or (u.is_public and not exists (
                select 1 from block b
                where (b.blocker_id = :me and b.blocked_id = u.id) or (b.blocker_id = u.id and b.blocked_id = :me))))
            """;

    private final JdbcClient jdbc;
    private final Outbox outbox;
    private final FeedCache feeds;

    SocialService(JdbcClient jdbc, Outbox outbox, FeedCache feeds) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.feeds = feeds;
    }

    public Player me(UUID me) {
        return jdbc.sql("select id, username, display_name, bio, is_public from app_user where id = ?")
                .param(me).query(Player.class).optional().orElseThrow(() -> ApiException.notFound("player"));
    }

    @Transactional
    public Player updateProfile(UUID me, String displayName, String bio, Boolean isPublic) {
        jdbc.sql("""
                update app_user set display_name = coalesce(:name, display_name), bio = coalesce(:bio, bio),
                                    is_public = coalesce(:public, is_public)
                where id = :me""")
                .param("name", displayName).param("bio", bio).param("public", isPublic).param("me", me).update();
        return me(me);
    }

    @Transactional
    public void deleteAccount(UUID me) {
        jdbc.sql("delete from app_user where id = ?").param(me).update();
    }

    /** A hidden player and a missing one look the same from outside. */
    public Player visiblePlayer(UUID me, String username) {
        return jdbc.sql("select u.id, u.username, u.display_name, u.bio, u.is_public from app_user u where u.username = :name and " + VISIBLE)
                .param("name", username).param("me", me).query(Player.class).optional()
                .orElseThrow(() -> ApiException.notFound("player"));
    }

    @Transactional
    public void follow(UUID me, String username) {
        UUID other = visiblePlayer(me, username).id();
        if (other.equals(me)) {
            throw ApiException.badRequest("you can't follow yourself");
        }
        jdbc.sql("insert into follow (follower_id, followee_id) values (?, ?) on conflict do nothing").params(me, other).update();
        feeds.evictAfterCommit(me);
    }

    @Transactional
    public void unfollow(UUID me, String username) {
        jdbc.sql("""
                delete from follow where follower_id = ?
                and followee_id = (select id from app_user where username = ?)""").params(me, username).update();
        feeds.evictAfterCommit(me);
    }

    /** Blocking also ends the follows between the two players. */
    @Transactional
    public void block(UUID me, String username) {
        UUID other = jdbc.sql("select id from app_user where username = ?").param(username).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("player"));
        if (other.equals(me)) {
            throw ApiException.badRequest("you can't block yourself");
        }
        jdbc.sql("insert into block (blocker_id, blocked_id) values (?, ?) on conflict do nothing").params(me, other).update();
        jdbc.sql("""
                delete from follow where (follower_id = :a and followee_id = :b) or (follower_id = :b and followee_id = :a)""")
                .param("a", me).param("b", other).update();
        feeds.evictAfterCommit(me);
        feeds.evictAfterCommit(other);
    }

    @Transactional
    public void unblock(UUID me, String username) {
        jdbc.sql("delete from block where blocker_id = ? and blocked_id = (select id from app_user where username = ?)")
                .params(me, username).update();
    }

    @Transactional
    public UUID publish(UUID me, NewActivity activity) {
        UUID id = UUID.randomUUID();
        Long catalogId = jdbc.sql("select id from game where dedup_key = ?")
                .param(TitleKey.of(activity.gameTitle())).query(Long.class).optional().orElse(null);
        Instant createdAt = jdbc.sql("""
                        insert into activity (id, user_id, kind, game_title, catalog_id, rating, review, minutes)
                        values (:id, :me, :kind, :title, :catalog, :rating, :review, :minutes) returning created_at""")
                .param("id", id).param("me", me).param("kind", activity.kind()).param("title", activity.gameTitle())
                .param("catalog", catalogId).param("rating", activity.rating()).param("review", activity.review())
                .param("minutes", activity.minutes())
                .query(OffsetDateTime.class).single().toInstant();
        UUID eventId = UUID.randomUUID();
        // Keyed by author: one player's activities stay in order.
        outbox.add(ActivityCreated.TOPIC, eventId, me.toString(), new ActivityCreated(eventId, id, me, catalogId, createdAt));
        return id;
    }

    @Transactional
    public void deleteActivity(UUID me, UUID activity) {
        // Feeds need no event: they are re-read from the database, where the row is gone.
        if (jdbc.sql("delete from activity where id = ? and user_id = ?").params(activity, me).update() == 0) {
            throw ApiException.notFound("activity");
        }
    }

    @Transactional
    public void like(UUID me, UUID activity) {
        boolean visible = jdbc.sql("select exists (select 1 from activity a join app_user u on u.id = a.user_id where a.id = :id and " + VISIBLE + ")")
                .param("id", activity).param("me", me).query(Boolean.class).single();
        if (!visible) {
            throw ApiException.notFound("activity");
        }
        jdbc.sql("insert into activity_like (activity_id, user_id) values (?, ?) on conflict do nothing").params(activity, me).update();
    }

    @Transactional
    public void unlike(UUID me, UUID activity) {
        jdbc.sql("delete from activity_like where activity_id = ? and user_id = ?").params(activity, me).update();
    }
}
