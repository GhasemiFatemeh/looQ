package com.restroom.queue;

import com.restroom.queue.reservation.QueueStore;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserAdminService {
  private final AuthService auth;
  private final QueueStore store;

  public UserAdminService(AuthService auth, QueueStore store) {
    this.auth = auth;
    this.store = store;
  }

  @Transactional
  public Object list(String actor) {
    store.admin(actor);
    return store
        .jdbc()
        .queryForList(
            "select id,username,first_name,last_name,email,role,enabled,mobile_number,created_at,updated_at from app_user order by created_at");
  }

  @Transactional
  public Object create(String actor, AdminApi.Create r) {
    store.admin(actor);
    auth.validate(r.password(), r.password());
    String id = UUID.randomUUID().toString();
    try {
      store
          .jdbc()
          .update(
              "insert into app_user(id,first_name,last_name,username,password_hash,email,role,enabled) values(?,?,?,?,?,?,?,?)",
              id,
              r.firstName(),
              r.lastName(),
              AuthService.normalize(r.username()),
              auth.encodePassword(r.password()),
              r.email(),
              r.role().name(),
              r.enabled() ? 1 : 0);
    } catch (DuplicateKeyException e) {
      throw new Failure("USERNAME_ALREADY_EXISTS", 409);
    }
    return auth.me(id);
  }

  @Transactional
  public Object patch(String actor, String id, AdminApi.Patch r) {
    store.admin(actor);
    var found = store.jdbc().queryForList("select id from app_user where id=? for update", id);
    if (found.isEmpty()) throw new Failure("USER_NOT_FOUND", 404);
    if (r.enabled() != null) {
      store
          .jdbc()
          .update(
              "update app_user set enabled=?,updated_at=systimestamp,token_version=token_version+1 where id=?",
              r.enabled() ? 1 : 0,
              id);
      if (!r.enabled())
        store.jdbc().update("update refresh_token set revoked=1 where user_id=?", id);
    }
    if (r.firstName() != null)
      store
          .jdbc()
          .update(
              "update app_user set first_name=?,updated_at=systimestamp where id=?",
              r.firstName(),
              id);
    if (r.lastName() != null)
      store
          .jdbc()
          .update(
              "update app_user set last_name=?,updated_at=systimestamp where id=?",
              r.lastName(),
              id);
    return auth.me(id);
  }

  @Transactional
  public void bootstrap(String username, String password) {
    if (store
            .jdbc()
            .queryForObject("select count(*) from app_user where role='ADMIN'", Integer.class)
        > 0) return;
    auth.validate(password, password);
    store
        .jdbc()
        .update(
            "insert into app_user(id,first_name,last_name,username,password_hash,role) values(?,'Office','Administrator',?,?,'ADMIN')",
            UUID.randomUUID().toString(),
            AuthService.normalize(username),
            auth.encodePassword(password));
  }
}
