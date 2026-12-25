package be.ayoubo.kwestd;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.DELETE;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;

import java.util.Map;

import org.junit.jupiter.api.Test;

class AuthTest extends IntegrationTest {

    @Test
    void registersAndSignsIn() {
        Player ana = register("ana");
        assertThat(call(ana, GET, "/api/v1/me", null).getBody().path("username").asText()).isEqualTo("ana");
        assertThat(status(null, POST, "/api/v1/auth/login", Map.of("email", "ANA@example.com", "password", "a long password"))).isEqualTo(200);
        assertThat(status(null, POST, "/api/v1/auth/login", Map.of("email", "ana@example.com", "password", "another password"))).isEqualTo(401);
        assertThat(status(null, POST, "/api/v1/auth/login", Map.of("email", "nobody@example.com", "password", "a long password"))).isEqualTo(401);
    }

    @Test
    void refusesRequestsWithoutAValidToken() {
        assertThat(status(null, GET, "/api/v1/me", null)).isEqualTo(401);
        assertThat(status(new Player("x", "not.a.token", ""), GET, "/api/v1/me", null)).isEqualTo(401);
    }

    @Test
    void refusesTakenReservedAndInvalidAccounts() {
        register("ana");
        assertThat(registration("other@example.com", "ANA", "a long password")).isEqualTo(409);
        assertThat(registration("Ana@Example.com", "ana2", "a long password")).isEqualTo(409);
        assertThat(registration("a@example.com", "admin", "a long password")).isEqualTo(400);
        assertThat(registration("a@example.com", "no spaces", "a long password")).isEqualTo(400);
        assertThat(registration("a@example.com", "bob", "short")).isEqualTo(400);
        // 40 characters but 80 bytes: more than BCrypt reads.
        assertThat(registration("a@example.com", "bob", "é".repeat(40))).isEqualTo(400);
    }

    @Test
    void replayingARefreshTokenSignsTheWholeFamilyOut() {
        String first = register("ana").refreshToken();
        var second = call(null, POST, "/api/v1/auth/refresh", Map.of("refresh_token", first));
        assertThat(second.getStatusCode().value()).isEqualTo(200);
        String newest = second.getBody().path("refresh_token").asText();

        assertThat(status(null, POST, "/api/v1/auth/refresh", Map.of("refresh_token", first))).isEqualTo(401);
        assertThat(status(null, POST, "/api/v1/auth/refresh", Map.of("refresh_token", newest))).isEqualTo(401);
    }

    @Test
    void anExpiredAccessTokenDoesNotPreventRenewingIt() {
        Player stale = new Player("ana", "expired.or.broken", register("ana").refreshToken());
        assertThat(status(stale, POST, "/api/v1/auth/refresh", Map.of("refresh_token", stale.refreshToken()))).isEqualTo(200);
    }

    @Test
    void hasNoPocketBaseSignInUnlessConfigured() {
        assertThat(status(null, POST, "/api/v1/auth/pocketbase", Map.of("token", "any"))).isEqualTo(404);
    }

    @Test
    void logoutEndsTheSession() {
        String token = register("ana").refreshToken();
        assertThat(status(null, POST, "/api/v1/auth/logout", Map.of("refresh_token", token))).isEqualTo(204);
        assertThat(status(null, POST, "/api/v1/auth/refresh", Map.of("refresh_token", token))).isEqualTo(401);
    }

    @Test
    void limitsLoginAttempts() {
        int last = 0;
        for (int n = 0; n < 31; n++) {
            last = status(null, POST, "/api/v1/auth/login", Map.of("email", "ana@example.com", "password", "guess " + n));
        }
        assertThat(last).isEqualTo(429);
    }

    @Test
    void deletesTheAccountAndItsData() {
        Player ana = register("ana");
        publish(ana, "Hades");
        assertThat(status(ana, DELETE, "/api/v1/me", null)).isEqualTo(204);
        assertThat(jdbc.sql("select (select count(*) from app_user) + (select count(*) from activity)").query(Long.class).single()).isZero();
        assertThat(status(ana, GET, "/api/v1/me", null)).isEqualTo(404);
    }

    private int registration(String email, String username, String password) {
        return status(null, POST, "/api/v1/auth/register", Map.of("email", email, "username", username, "password", password));
    }
}
