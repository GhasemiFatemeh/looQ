package com.restroom.queue;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.*;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class Security {
  @Bean
  PasswordEncoder passwords() {
    return new BCryptPasswordEncoder();
  }

  byte[] key(AuthProperties c) {
    byte[] k = java.util.Base64.getDecoder().decode(c.secret());
    if (k.length < 32)
      throw new IllegalArgumentException("JWT_SECRET must be base64 with at least 32 random bytes");
    return k;
  }

  @Bean
  JwtEncoder encoder(AuthProperties c) {
    return new NimbusJwtEncoder(new ImmutableSecret<>(key(c)));
  }

  @Bean
  JwtDecoder decoder(AuthProperties c, JdbcTemplate db) {
    var d =
        NimbusJwtDecoder.withSecretKey(new SecretKeySpec(key(c), "HmacSHA256"))
            .macAlgorithm(org.springframework.security.oauth2.jose.jws.MacAlgorithm.HS256)
            .build();
    d.setJwtValidator(
        new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefault(),
            token -> {
              var rows =
                  db.queryForList(
                      "select enabled,token_version from app_user where id=?", token.getSubject());
              if (!rows.isEmpty()) {
                var u = rows.getFirst();
                if (((Number) u.get("ENABLED")).intValue() == 1
                    && token.getClaim("ver") instanceof Number n
                    && n.longValue() == ((Number) u.get("TOKEN_VERSION")).longValue())
                  return OAuth2TokenValidatorResult.success();
              }
              return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
            }));
    return d;
  }

  @Bean
  SecurityFilterChain chain(HttpSecurity h, RateLimit rate) throws Exception {
    return h.cors(c -> {})
        .csrf(c -> c.disable())
        .sessionManagement(c -> c.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            c ->
                c.requestMatchers(
                        "/",
                        "/index.html",
                        "/signin",
                        "/signup",
                        "/tv",
                        "/panel",
                        "/panel/**",
                        "/assets/**",
                        "/favicon.ico",
                        "/favicon.svg",
                        "/api/v1/auth/register",
                        "/api/v1/auth/login",
                        "/api/v1/auth/refresh",
                        "/actuator/health",
                        "/v3/api-docs/**",
                        "/swagger-ui/**")
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .oauth2ResourceServer(c -> c.jwt(j -> {}))
        .addFilterBefore(
            rate,
            org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
                .class)
        .build();
  }
}
