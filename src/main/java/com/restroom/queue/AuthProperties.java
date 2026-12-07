package com.restroom.queue;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.auth")
public record AuthProperties(
    boolean registrationEnabled,
    Duration accessTokenExpiration,
    @org.springframework.boot.context.properties.bind.DefaultValue("8h")
        Duration adminAccessTokenExpiration,
    Duration refreshTokenExpiration,
    int minimumPasswordLength,
    String secret) {}
