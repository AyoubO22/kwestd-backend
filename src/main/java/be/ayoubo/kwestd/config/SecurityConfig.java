package be.ayoubo.kwestd.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.actuate.autoconfigure.security.servlet.EndpointRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@ConditionalOnWebApplication
class SecurityConfig {

    private static final BearerTokenResolver TOKENS = new DefaultBearerTokenResolver();

    @Bean
    SecurityFilterChain api(HttpSecurity http) throws Exception {
        return http
                // Tokens travel in the Authorization header, never in a cookie: no CSRF surface.
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests
                        // Served on the management port, which stays inside the private network.
                        .requestMatchers(EndpointRequest.toAnyEndpoint()).permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/**").permitAll()
                        .requestMatchers("/docs", "/swagger-ui/**", "/v3/api-docs/**").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(server -> server.jwt(Customizer.withDefaults()).bearerTokenResolver(SecurityConfig::token))
                .build();
    }

    // Clients often attach their token to every request. An expired one must not get in the way of
    // the very call that renews it.
    private static String token(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/api/v1/auth/") ? null : TOKENS.resolve(request);
    }
}
