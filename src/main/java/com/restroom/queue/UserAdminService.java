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
    return users(null, null);
  }

  @Transactional
  public Object list(String actor, Integer page, Integer size) {
    store.admin(actor);
    if (page == null && size == null) return users(null, null);
    int p = page == null ? 0 : page, n = size == null ? 20 : size;
    if (p < 0 || n < 1 || n > 100) throw new Failure("INVALID_PAGE", 400);
    return new ListsApi.Page(
        users(p, n),
        p,
        n,
        store.jdbc().queryForObject("select count(*) from app_user", Long.class));
  }

  private List<Map<String, Object>> users(Integer page, Integer size) {
    String sql =
        """
 select u.id "ID",u.username "USERNAME",u.first_name "FIRST_NAME",u.last_name "LAST_NAME",u.email "EMAIL",
 u.role "ROLE",u.enabled "ENABLED",u.mobile_number "MOBILE_NUMBER",u.created_at "CREATED_AT",u.updated_at "UPDATED_AT",
 u.platform_role "platformRole",m.status "membershipStatus",o.name "organizationName",t.name "teamName",
 array(select floor_id from floor_admin where user_id=u.id order by floor_id) "floorAdminFloorIds",
 array(select team_id from team_manager where user_id=u.id order by team_id) "managedTeamIds"
 from app_user u left join membership m on m.user_id=u.id left join organization o on o.id=m.organization_id
 left join team t on t.id=m.team_id order by u.created_at,u.id
 """;
    return page == null
        ? store.jdbc().query(sql, ListsApi.ROW)
        : store.jdbc().query(sql + " limit ? offset ?", ListsApi.ROW, size, (long) page * size);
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
    if (r.role() == AdminApi.Role.ADMIN)
      store.jdbc().update("update app_user set platform_role='SUPER_ADMIN' where id=?", id);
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
              "update app_user set enabled=?,updated_at=current_timestamp,token_version=token_version+1 where id=?",
              r.enabled() ? 1 : 0,
              id);
      if (!r.enabled())
        store.jdbc().update("update refresh_token set revoked=1 where user_id=?", id);
    }
    if (r.firstName() != null)
      store
          .jdbc()
          .update(
              "update app_user set first_name=?,updated_at=current_timestamp where id=?",
              r.firstName(),
              id);
    if (r.lastName() != null)
      store
          .jdbc()
          .update(
              "update app_user set last_name=?,updated_at=current_timestamp where id=?",
              r.lastName(),
              id);
    return auth.me(id);
  }

  @Transactional
  public void bootstrap(String username, String password) {
    if (!store
        .jdbc()
        .queryForList(
            "select 1 from app_user where lower(trim(username))=?", AuthService.normalize(username))
        .isEmpty()) return;
    if (store
            .jdbc()
            .queryForObject(
                "select count(*) from app_user where platform_role='SUPER_ADMIN'", Integer.class)
        > 0) return;
    auth.validate(password, password);
    store
        .jdbc()
        .update(
            "insert into app_user(id,first_name,last_name,username,password_hash,role,platform_role) values(?,'Office','Administrator',?,?,'ADMIN','SUPER_ADMIN')",
            UUID.randomUUID().toString(),
            AuthService.normalize(username),
            auth.encodePassword(password));
  }
}
