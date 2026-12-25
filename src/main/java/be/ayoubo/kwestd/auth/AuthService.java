package be.ayoubo.kwestd.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import be.ayoubo.kwestd.common.ApiException;
import be.ayoubo.kwestd.config.CryptoConfig;
import be.ayoubo.kwestd.config.KwestdProperties;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AuthService {

    public record Tokens(String accessToken, String refreshToken, long expiresIn) {}

    public record Access(UUID playerId, String accessToken, long expiresIn) {}

    private record Credentials(UUID id, String passwordHash) {}

    private record StoredToken(UUID userId, UUID familyId, boolean used, boolean expired) {}

    private static final Set<String> RESERVED = Set.of("admin", "administrator", "moderator", "support", "kwestd", "gameboxd", "system");

    private final JdbcClient jdbc;
    private final PasswordEncoder passwords;
    private final JwtEncoder jwt;
    private final KwestdProperties properties;
    private final PocketBase pocketBase;
    private final TransactionTemplate tx;
    private final SecureRandom random = new SecureRandom();
    private final String decoyHash;

    AuthService(JdbcClient jdbc, PasswordEncoder passwords, JwtEncoder jwt, KwestdProperties properties,
                PocketBase pocketBase, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.jwt = jwt;
        this.properties = properties;
        this.pocketBase = pocketBase;
        this.tx = tx;
        this.decoyHash = passwords.encode("decoy");
    }

    @Transactional
    public Tokens register(String email, String username, String password) {
        requireOwnAccounts();
        String name = username.toLowerCase(Locale.ROOT);
        if (RESERVED.contains(name)) {
            throw ApiException.badRequest("reserved username");
        }
        checkLength(password);
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("insert into app_user (id, email, username, password_hash) values (?, ?, ?, ?)")
                    .params(id, email, name, passwords.encode(password)).update();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "email or username already taken");
        }
        return issue(id, UUID.randomUUID());
    }

    @Transactional
    public Tokens login(String email, String password) {
        requireOwnAccounts();
        checkLength(password);
        Optional<Credentials> user = jdbc.sql("select id, password_hash from app_user where lower(email) = lower(?)")
                .param(email).query(Credentials.class).optional();
        // Hash even when the account doesn't exist, so response time doesn't reveal who has one.
        boolean valid = passwords.matches(password, user.map(Credentials::passwordHash).orElse(decoyHash));
        if (user.isEmpty() || !valid) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "wrong email or password");
        }
        return issue(user.get().id(), UUID.randomUUID());
    }

    /**
     * Opens a session for a player of the app's main server, under the same id. They stay private here:
     * blocks and the public/private switch live on that server, so this one can't tell who may see them.
     */
    public Access link(String pocketBaseToken) {
        PocketBase.Player player = pocketBase.whoIs(pocketBaseToken); // before the transaction: no connection is held meanwhile
        tx.executeWithoutResult(status -> {
            // That server decides who has a username. Someone still holding it here has since changed theirs.
            jdbc.sql("""
                    update app_user set username = 'old_' || left(replace(id::text, '-', ''), 16)
                    where username = ? and id <> ? and linked_seen_at is not null""").params(player.username(), player.id()).update();
            jdbc.sql("""
                    insert into app_user (id, username, is_public, linked_seen_at) values (?, ?, false, now())
                    on conflict (id) do update set username = excluded.username, linked_seen_at = now()""")
                    .params(player.id(), player.username()).update();
        });
        return new Access(player.id(), accessToken(player.id()), properties.accessTokenTtl().toSeconds());
    }

    /** Covers accounts deleted on the main server while this one was down. The app sends its library again when it returns. */
    @Transactional
    public void deleteUnseenLinkedPlayers() {
        jdbc.sql("delete from app_user where linked_seen_at < now() - interval '30 days'").update();
    }

    private void requireOwnAccounts() {
        if (pocketBase.isConfigured()) {
            throw ApiException.notFound("password sign-in");
        }
    }

    /** Each refresh token works once. A second use means it leaked: everyone holding that family is signed out. */
    @Transactional(noRollbackFor = ApiException.class)
    public Tokens refresh(String refreshToken) {
        byte[] hash = sha256(refreshToken);
        StoredToken stored = jdbc.sql("""
                        select user_id, family_id, used_at is not null as used, expires_at <= now() as expired
                        from refresh_token where token_hash = ? for update""")
                .param(hash).query(StoredToken.class).optional()
                .orElseThrow(AuthService::invalidToken);
        if (stored.used()) {
            jdbc.sql("delete from refresh_token where family_id = ?").param(stored.familyId()).update();
            throw invalidToken();
        }
        if (stored.expired()) {
            throw invalidToken();
        }
        jdbc.sql("update refresh_token set used_at = now() where token_hash = ?").param(hash).update();
        return issue(stored.userId(), stored.familyId());
    }

    @Transactional
    public void logout(String refreshToken) {
        jdbc.sql("""
                delete from refresh_token
                where family_id = (select family_id from refresh_token where token_hash = ?)""")
                .param(sha256(refreshToken)).update();
    }

    @Transactional
    public void deleteExpiredTokens() {
        jdbc.sql("delete from refresh_token where expires_at < now()").update();
    }

    private String accessToken(UUID user) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(CryptoConfig.ISSUER).subject(user.toString())
                .issuedAt(now).expiresAt(now.plus(properties.accessTokenTtl())).build();
        return jwt.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    private Tokens issue(UUID user, UUID family) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String refresh = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        jdbc.sql("insert into refresh_token (token_hash, user_id, family_id, expires_at) values (?, ?, ?, ?)")
                .params(sha256(refresh), user, family, Instant.now().plus(properties.refreshTokenTtl()).atOffset(ZoneOffset.UTC)).update();
        return new Tokens(accessToken(user), refresh, properties.accessTokenTtl().toSeconds());
    }

    // BCrypt ignores everything after 72 bytes.
    private static void checkLength(String password) {
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw ApiException.badRequest("password is too long");
        }
    }

    private static ApiException invalidToken() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "invalid refresh token");
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
