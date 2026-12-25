package be.ayoubo.kwestd.auth;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import be.ayoubo.kwestd.common.ApiException;
import be.ayoubo.kwestd.config.KwestdProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** The app's main server, which holds the accounts. It says whose token this is; tokens are never read here. */
@Component
class PocketBase {

    record Player(UUID id, String username) {}

    private static final Logger log = LoggerFactory.getLogger(PocketBase.class);

    private final Optional<RestClient> client;

    PocketBase(KwestdProperties properties, RestClient.Builder builder) {
        String url = properties.pocketbaseUrl();
        if (url == null || url.isBlank()) {
            client = Optional.empty();
            return;
        }
        var requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        requests.setReadTimeout(Duration.ofSeconds(5));
        client = Optional.of(builder.baseUrl(url).requestFactory(requests).build());
    }

    boolean isConfigured() {
        return client.isPresent();
    }

    Player whoIs(String token) {
        RestClient server = client.orElseThrow(() -> ApiException.notFound("PocketBase sign-in"));
        try {
            Player player = server.get().uri("/api/gameboxd/me").header(HttpHeaders.AUTHORIZATION, token).retrieve().body(Player.class);
            if (player == null || player.id() == null || player.username() == null) {
                throw new RestClientException("incomplete answer");
            }
            return player;
        } catch (HttpClientErrorException.Unauthorized | HttpClientErrorException.Forbidden e) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid PocketBase token");
        } catch (RestClientException e) {
            log.warn("PocketBase can't confirm a player: {}", e.toString());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "the account server doesn't answer");
        }
    }
}
