package com.restroom.queue;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {
  private final JdbcTemplate db;
  private final PasswordEncoder passwords;
  private final AuthProperties config;
  private final JwtEncoder jwt;

  private final Clock clock;

  public AuthService(
      JdbcTemplate db, PasswordEncoder passwords, AuthProperties config, JwtEncoder jwt) {
    this(db, passwords, config, jwt, Clock.systemUTC());
  }

  @org.springframework.beans.factory.annotation.Autowired
  public AuthService(
      JdbcTemplate db,
      PasswordEncoder passwords,
      AuthProperties config,
      JwtEncoder jwt,
      Clock clock) {
    this.db = db;
    this.passwords = passwords;
    this.config = config;
    this.jwt = jwt;
    this.clock = clock;
  }

  public String encodePassword(String password) {
    return passwords.encode(password);
  }

  static String normalize(String s) {
    return s.trim().toLowerCase(Locale.ROOT);
  }

  static String hash(String s) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  public void validate(String p, String confirm) {
    if (!p.equals(confirm)) throw new Failure("PASSWORD_MISMATCH", 400);
    if (p.length() < Math.max(8, config.minimumPasswordLength())
        || p.getBytes(StandardCharsets.UTF_8).length > 72)
      throw new Failure("INVALID_PASSWORD", 400);
  }

  @Transactional
  public Object register(AuthApi.Register r) {
    if (!config.registrationEnabled()) throw new Failure("REGISTRATION_DISABLED", 403);
    validate(r.password(), r.confirmPassword());
    String id = UUID.randomUUID().toString();
    try {
      db.update(
          "insert into app_user(id,first_name,last_name,username,password_hash,email,mobile_number) values(?,?,?,?,?,?,?)",
          id,
          r.firstName(),
          r.lastName(),
          normalize(r.username()),
          passwords.encode(r.password()),
          r.email(),
          r.mobileNumber());
    } catch (DuplicateKeyException e) {
      throw new Failure("USERNAME_ALREADY_EXISTS", 409);
    }
    return me(id);
  }

  Map<String, Object> user(String id) {
    var rows = db.queryForList("select * from app_user where id=? for update", id);
    if (rows.isEmpty()) throw new Failure("INVALID_CREDENTIALS", 401);
    var u = rows.getFirst();
    if (((Number) u.get("ENABLED")).intValue() != 1) throw new Failure("ACCOUNT_DISABLED", 403);
    return u;
  }

  @Transactional
  public Object login(AuthApi.Login r) {
    var ids =
        db.queryForList(
            "select id from app_user where lower(trim(username))=?",
            String.class,
            normalize(r.username()));
    if (ids.isEmpty()) throw new Failure("INVALID_CREDENTIALS", 401);
    var u = user(ids.getFirst());
    if (!passwords.matches(r.password(), (String) u.get("PASSWORD_HASH")))
      throw new Failure("INVALID_CREDENTIALS", 401);
    return tokens(u);
  }

  Object tokens(Map<String, Object> u) {
    var now = clock.instant();
    Duration expiration =
        "ADMIN".equals(u.get("ROLE"))
            ? config.adminAccessTokenExpiration()
            : config.accessTokenExpiration();
    byte[] bytes = new byte[48];
    new SecureRandom().nextBytes(bytes);
    String refresh = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    db.update(
        "insert into refresh_token(token_hash,user_id,expires_at) values(?,?,?)",
        hash(refresh),
        u.get("ID"),
        OffsetDateTime.ofInstant(now.plus(config.refreshTokenExpiration()), ZoneOffset.UTC));
    var claims =
        JwtClaimsSet.builder()
            .subject((String) u.get("ID"))
            .issuedAt(now)
            .expiresAt(now.plus(expiration))
            .claim("ver", ((Number) u.get("TOKEN_VERSION")).longValue())
            .build();
    String access =
        jwt.encode(
                JwtEncoderParameters.from(
                    JwsHeader.with(org.springframework.security.oauth2.jose.jws.MacAlgorithm.HS256)
                        .build(),
                    claims))
            .getTokenValue();
    return Map.of(
        "accessToken",
        access,
        "refreshToken",
        refresh,
        "tokenType",
        "Bearer",
        "expiresIn",
        expiration.toSeconds());
  }

  @Transactional
  public Object refresh(String token) {
    String h = hash(token);
    var ids =
        db.queryForList("select user_id from refresh_token where token_hash=?", String.class, h);
    if (ids.isEmpty()) throw new Failure("INVALID_REFRESH_TOKEN", 401);
    var u = user(ids.getFirst());
    var r = db.queryForMap("select revoked from refresh_token where token_hash=? for update", h);
    if (((Number) r.get("REVOKED")).intValue() != 0)
      throw new Failure("INVALID_REFRESH_TOKEN", 401);
    if (db.queryForObject(
            "select case when expires_at <= systimestamp then 1 else 0 end from refresh_token where token_hash=?",
            Integer.class,
            h)
        == 1) throw new Failure("REFRESH_TOKEN_EXPIRED", 401);
    db.update("update refresh_token set revoked=1 where token_hash=?", h);
    return tokens(u);
  }

  @Transactional
  public void revoke(String id) {
    user(id);
    db.update("update refresh_token set revoked=1 where user_id=?", id);
  }

  @Transactional
  public void change(String id, AuthApi.Change r) {
    var u = user(id);
    if (!passwords.matches(r.currentPassword(), (String) u.get("PASSWORD_HASH")))
      throw new Failure("INVALID_PASSWORD", 400);
    validate(r.password(), r.confirmPassword());
    db.update(
        "update app_user set password_hash=?,token_version=token_version+1 where id=?",
        passwords.encode(r.password()),
        id);
    revoke(id);
  }

  @Transactional
  public void disable(String actor, String target) {
    var admin = user(actor);
    if (!"ADMIN".equals(admin.get("ROLE"))) throw new Failure("ACCESS_DENIED", 403);
    user(target);
    db.update("update app_user set enabled=0,token_version=token_version+1 where id=?", target);
    db.update("update refresh_token set revoked=1 where user_id=?", target);
  }

  public Object me(String id) {
    return db.queryForMap(
        "select id,first_name,last_name,username,email,role,enabled,mobile_number from app_user where id=?",
        id);
  }
}
