package com.restroom.queue;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
@ConfigurationProperties("app.auth")
public record AuthProperties(boolean registrationEnabled, Duration accessTokenExpiration, Duration refreshTokenExpiration, int minimumPasswordLength, String secret) {}
