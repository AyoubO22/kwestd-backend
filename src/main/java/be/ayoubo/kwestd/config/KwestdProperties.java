package be.ayoubo.kwestd.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("kwestd")
public record KwestdProperties(String jwtSecret, Duration accessTokenTtl, Duration refreshTokenTtl, Limits limits) {

    public record Limits(int registerPerHour, int loginPerHour, int activitiesPerHour, int followsPerHour) {}
}
