package be.ayoubo.kwestd.library;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import be.ayoubo.kwestd.auth.CurrentUser;
import be.ayoubo.kwestd.library.LibraryService.Game;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class LibraryController {

    // removeAll is camelCase in the app's payload, unlike the other fields.
    record Change(@Size(max = 500) List<@NotNull @Valid Game> upsert, @Size(max = 10_000) List<@NotNull UUID> remove,
                  @JsonProperty("removeAll") boolean removeAll) {}

    private final LibraryService library;

    LibraryController(LibraryService library) {
        this.library = library;
    }

    @PostMapping("/library/sync")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void sync(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Change change) {
        library.sync(CurrentUser.id(jwt), Objects.requireNonNullElse(change.upsert(), List.of()),
                Objects.requireNonNullElse(change.remove(), List.of()), change.removeAll());
    }

    @GetMapping("/players/{username}/library")
    LibraryService.Page read(@AuthenticationPrincipal Jwt jwt, @PathVariable String username,
                             @RequestParam(required = false) UUID cursor,
                             @RequestParam(defaultValue = "100") @Min(1) @Max(500) int limit) {
        return library.read(CurrentUser.id(jwt), username, cursor, limit);
    }
}
