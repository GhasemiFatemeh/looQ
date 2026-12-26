package com.restroom.queue;

import com.restroom.queue.reservation.QueueStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
public class MobileApi {
  private final JdbcTemplate db;
  private final AuthService auth;
  private final QueueStore store;

  public MobileApi(JdbcTemplate db, AuthService auth, QueueStore store) {
    this.db = db;
    this.auth = auth;
    this.store = store;
  }

  public record Mobile(@Pattern(regexp = "09[0-9]{9}") String mobileNumber) {}

  @PutMapping("/api/v1/auth/me/mobile-number")
  @Transactional
  public Object own(Authentication actor, @Valid @RequestBody Mobile request) {
    return save(actor.getName(), request.mobileNumber());
  }

  @PutMapping("/api/v1/admin/users/{id}/mobile-number")
  @Transactional
  public Object admin(
      Authentication actor, @PathVariable String id, @Valid @RequestBody Mobile request) {
    store.admin(actor.getName());
    return save(id, request.mobileNumber());
  }

  private Object save(String id, String mobile) {
    if (db.update(
            "update app_user set mobile_number=?,updated_at=current_timestamp where id=?",
            mobile,
            id)
        != 1) throw new Failure("USER_NOT_FOUND", 404);
    return auth.me(id);
  }
}
