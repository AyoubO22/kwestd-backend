package be.ayoubo.kwestd.social;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import be.ayoubo.kwestd.auth.CurrentUser;
import be.ayoubo.kwestd.common.RateLimiter;
import be.ayoubo.kwestd.config.KwestdProperties;
import be.ayoubo.kwestd.social.SocialService.NewActivity;
import be.ayoubo.kwestd.social.SocialService.Player;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class SocialController {

    record ProfileChange(@Size(max = 40) String displayName, @Size(max = 160) String bio, Boolean isPublic) {}

    record ActivityBody(
            @NotNull @Pattern(regexp = "played|completed|platinum|rated|reviewed|added") String kind,
            @NotBlank @Size(max = 200) String gameTitle,
            @DecimalMin("0.5") @DecimalMax("5") BigDecimal rating,
            @Size(max = 2000) String review,
            @PositiveOrZero Integer minutes) {

        @AssertTrue(message = "ratings go by half stars")
        boolean isRatingHalfStep() {
            return rating == null || rating.remainder(new BigDecimal("0.5")).signum() == 0;
        }
    }

    private final SocialService social;
    private final RateLimiter limiter;
    private final KwestdProperties.Limits limits;

    SocialController(SocialService social, RateLimiter limiter, KwestdProperties properties) {
        this.social = social;
        this.limiter = limiter;
        this.limits = properties.limits();
    }

    @GetMapping("/me")
    Player me(@AuthenticationPrincipal Jwt jwt) {
        return social.me(CurrentUser.id(jwt));
    }

    @PatchMapping("/me")
    Player update(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody ProfileChange body) {
        return social.updateProfile(CurrentUser.id(jwt), body.displayName(), body.bio(), body.isPublic());
    }

    @DeleteMapping("/me")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteAccount(@AuthenticationPrincipal Jwt jwt) {
        social.deleteAccount(CurrentUser.id(jwt));
    }

    @GetMapping("/players/{username}")
    Player player(@AuthenticationPrincipal Jwt jwt, @PathVariable String username) {
        return social.visiblePlayer(CurrentUser.id(jwt), username);
    }

    @PutMapping("/players/{username}/follow")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void follow(@AuthenticationPrincipal Jwt jwt, @PathVariable String username) {
        limiter.check("follow", jwt.getSubject(), limits.followsPerHour());
        social.follow(CurrentUser.id(jwt), username);
    }

    @DeleteMapping("/players/{username}/follow")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void unfollow(@AuthenticationPrincipal Jwt jwt, @PathVariable String username) {
        social.unfollow(CurrentUser.id(jwt), username);
    }

    @PutMapping("/players/{username}/block")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void block(@AuthenticationPrincipal Jwt jwt, @PathVariable String username) {
        social.block(CurrentUser.id(jwt), username);
    }

    @DeleteMapping("/players/{username}/block")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void unblock(@AuthenticationPrincipal Jwt jwt, @PathVariable String username) {
        social.unblock(CurrentUser.id(jwt), username);
    }

    @PostMapping("/activities")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, UUID> publish(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody ActivityBody body) {
        limiter.check("activity", jwt.getSubject(), limits.activitiesPerHour());
        return Map.of("id", social.publish(CurrentUser.id(jwt),
                new NewActivity(body.kind(), body.gameTitle(), body.rating(), body.review(), body.minutes())));
    }

    @DeleteMapping("/activities/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteActivity(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        social.deleteActivity(CurrentUser.id(jwt), id);
    }

    @PutMapping("/activities/{id}/like")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void like(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        social.like(CurrentUser.id(jwt), id);
    }

    @DeleteMapping("/activities/{id}/like")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void unlike(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        social.unlike(CurrentUser.id(jwt), id);
    }
}
