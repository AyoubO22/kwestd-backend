package be.ayoubo.kwestd.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("kwestd")
public record KwestdProperties(String jwtSecret, Duration accessTokenTtl, Duration refreshTokenTtl, String pocketbaseUrl,
                               Limits limits) {

    public record Limits(int registerPerHour, int loginPerHour, int linkPerHour, int activitiesPerHour, int followsPerHour) {}
}
