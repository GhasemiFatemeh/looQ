package com.restroom.queue.config;

import java.util.*;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.web.cors.*;

@Configuration
public class CorsConfig {
  @Bean
  public CorsConfigurationSource corsConfigurationSource(Environment env) {
    var c = new CorsConfiguration();
    String origins = env.getProperty("app.cors.allowed-origins", "");
    if (origins.contains("*")) throw new IllegalArgumentException("Explicit CORS origins required");
    c.setAllowedOrigins(origins.isBlank() ? List.of() : Arrays.asList(origins.split(",")));
    c.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "OPTIONS"));
    c.setAllowedHeaders(
        List.of("Authorization", "Content-Type", "Idempotency-Key", "Last-Event-ID"));
    c.setMaxAge(3600L);
    var source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/**", c);
    return source;
  }
}
