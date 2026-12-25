package be.ayoubo.kwestd;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.DELETE;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import be.ayoubo.kwestd.auth.AuthService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

class LinkedPlayerTest extends IntegrationTest {

    private static final String ANA = "11111111-1111-4111-8111-111111111111";
    private static final String BOB = "22222222-2222-4222-8222-222222222222";
    /** Token to answer; any other token gets a 401, as PocketBase does. */
    private static final Map<String, String> ANSWERS = new ConcurrentHashMap<>();
    private static final HttpServer POCKETBASE = start();

    @Autowired
    private AuthService auth;

    private static HttpServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/gameboxd/me", exchange -> {
                String answer = ANSWERS.get(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
                byte[] body = (answer == null ? "{}" : answer).getBytes();
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(answer == null ? 401 : answer.isEmpty() ? 500 : 200, body.length == 0 ? -1 : body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void pocketBase(DynamicPropertyRegistry registry) {
        registry.add("kwestd.pocketbase-url", () -> "http://127.0.0.1:" + POCKETBASE.getAddress().getPort());
    }

    @BeforeEach
    void players() {
        ANSWERS.clear();
        ANSWERS.put("ana-token", answer(ANA, "ana"));
        ANSWERS.put("bob-token", answer(BOB, "bob"));
    }

    @Test
    void keepsTheSameIdAndDataFromOneSessionToTheNext() {
        Player ana = link("ana-token");
        var change = Map.of("upsert", List.of(entry("Hades", "completed", 5, 0)));
        assertThat(status(ana, POST, "/api/v1/library/sync", change)).isEqualTo(204);

        Player again = link("ana-token");
        assertThat(call(again, GET, "/api/v1/me", null).getBody().path("id").asText()).isEqualTo(ANA);
        assertThat(call(again, GET, "/api/v1/players/ana/library", null).getBody().path("games")).hasSize(1);
        assertThat(jdbc.sql("select count(*) from app_user").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void hidesLinkedPlayersFromEachOther() {
        link("ana-token");
        assertThat(status(link("bob-token"), GET, "/api/v1/players/ana/library", null)).isEqualTo(404);
    }

    @Test
    void refusesUnknownTokensAndReportsAnOutage() {
        assertThat(status(null, POST, "/api/v1/auth/pocketbase", Map.of("token", "forged"))).isEqualTo(401);
        ANSWERS.put("ana-token", "");
        assertThat(status(null, POST, "/api/v1/auth/pocketbase", Map.of("token", "ana-token"))).isEqualTo(503);
        assertThat(jdbc.sql("select count(*) from app_user").query(Long.class).single()).isZero();
    }

    @Test
    void followsUsernamesThatChangeHands() {
        link("ana-token");
        ANSWERS.put("bob-token", answer(BOB, "ana"));
        assertThat(call(link("bob-token"), GET, "/api/v1/me", null).getBody().path("username").asText()).isEqualTo("ana");
        ANSWERS.put("ana-token", answer(ANA, "ana_new"));
        assertThat(call(link("ana-token"), GET, "/api/v1/me", null).getBody().path("username").asText()).isEqualTo("ana_new");
    }

    @Test
    void closesItsOwnSignUp() {
        var body = Map.of("email", "eve@example.com", "username", "eve", "password", "a long password");
        assertThat(status(null, POST, "/api/v1/auth/register", body)).isEqualTo(404);
        assertThat(status(null, POST, "/api/v1/auth/login", Map.of("email", "eve@example.com", "password", "a long password"))).isEqualTo(404);
    }

    @Test
    void forgetsPlayersOnRequestOrAfterAMonth() {
        assertThat(status(link("ana-token"), DELETE, "/api/v1/me", null)).isEqualTo(204);
        link("ana-token");
        link("bob-token");
        jdbc.sql("update app_user set linked_seen_at = now() - interval '31 days' where username = 'ana'").update();
        auth.deleteUnseenLinkedPlayers();
        assertThat(jdbc.sql("select username from app_user").query(String.class).list()).containsExactly("bob");
    }

    private Player link(String token) {
        var response = call(null, POST, "/api/v1/auth/pocketbase", Map.of("token", token));
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        return new Player("", response.getBody().path("access_token").asText(), "");
    }

    private static String answer(String id, String username) {
        return "{\"id\":\"%s\",\"username\":\"%s\"}".formatted(id, username);
    }
}
