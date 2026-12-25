package be.ayoubo.kwestd.reco;

import be.ayoubo.kwestd.auth.CurrentUser;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RecommendationController {

    private final RecommendationService recommendations;

    RecommendationController(RecommendationService recommendations) {
        this.recommendations = recommendations;
    }

    @GetMapping("/api/v1/me/recommendations")
    RecommendationService.Recommendations recommend(@AuthenticationPrincipal Jwt jwt,
                                                    @RequestParam(defaultValue = "20") @Min(1) @Max(50) int limit) {
        return recommendations.recommend(CurrentUser.id(jwt), limit);
    }
}
