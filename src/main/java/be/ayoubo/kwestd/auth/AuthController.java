package be.ayoubo.kwestd.auth;

import be.ayoubo.kwestd.auth.AuthService.Tokens;
import be.ayoubo.kwestd.common.RateLimiter;
import be.ayoubo.kwestd.config.KwestdProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

    record Registration(@NotBlank @Email @Size(max = 254) String email,
                        @NotNull @Pattern(regexp = "[A-Za-z0-9_]{3,20}") String username,
                        @NotNull @Size(min = 10, max = 72) String password) {}

    record Login(@NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 72) String password) {}

    record Refresh(@NotBlank @Size(max = 100) String refreshToken) {}

    record PocketBaseSession(@NotBlank @Size(max = 2000) String token) {}

    private final AuthService auth;
    private final RateLimiter limiter;
    private final KwestdProperties.Limits limits;

    AuthController(AuthService auth, RateLimiter limiter, KwestdProperties properties) {
        this.auth = auth;
        this.limiter = limiter;
        this.limits = properties.limits();
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    Tokens register(@Valid @RequestBody Registration body, HttpServletRequest request) {
        limiter.check("register", request.getRemoteAddr(), limits.registerPerHour());
        return auth.register(body.email(), body.username(), body.password());
    }

    @PostMapping("/login")
    Tokens login(@Valid @RequestBody Login body, HttpServletRequest request) {
        limiter.check("login", request.getRemoteAddr(), limits.loginPerHour());
        return auth.login(body.email(), body.password());
    }

    /** For the iOS app: trades its PocketBase token for a short session here. Ask again when it expires. */
    @PostMapping("/pocketbase")
    AuthService.Access link(@Valid @RequestBody PocketBaseSession body, HttpServletRequest request) {
        limiter.check("link", request.getRemoteAddr(), limits.linkPerHour());
        return auth.link(body.token());
    }

    @PostMapping("/refresh")
    Tokens refresh(@Valid @RequestBody Refresh body) {
        return auth.refresh(body.refreshToken());
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(@Valid @RequestBody Refresh body) {
        auth.logout(body.refreshToken());
    }
}
