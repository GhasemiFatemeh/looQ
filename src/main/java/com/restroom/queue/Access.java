package com.restroom.queue;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class Access {
  final JdbcTemplate db;

  public Access(JdbcTemplate db) {
    this.db = db;
  }

  public record Scope(
      String user,
      boolean root,
      Long org,
      Long team,
      Long home,
      Integer unit,
      List<Long> floors,
      List<Long> teams) {
    public void require(boolean allowed) {
      if (!allowed) throw new Failure("ACCESS_DENIED", 403);
    }

    public void member(long id) {
      require(root || Objects.equals(org, id));
    }

    public boolean manages(long floor) {
      return root || floors.contains(floor);
    }

    public boolean managesTeam(Long id) {
      return root || id != null && teams.contains(id);
    }

    public boolean visible(Long dedicated) {
      return dedicated == null || Objects.equals(team, dedicated);
    }
  }

  public Scope scope(String user) {
    var rows =
        db.query(
            """
 select u.platform_role,m.organization_id,t.id,t.unit_number,
 coalesce(t.floor_id,(select id from enabled_floor where organization_id=m.organization_id order by floor_number limit 1)) home,
 array(select floor_id from floor_admin where user_id=m.user_id order by floor_id) floors,
 array(select team_id from team_manager where user_id=m.user_id order by team_id) teams
 from app_user u left join membership m on u.id=m.user_id and m.status='ACTIVE'
 left join enabled_team t on t.id=m.team_id where u.id=? and u.enabled=1
 """,
            (r, n) ->
                new Scope(
                    user,
                    "SUPER_ADMIN".equals(r.getString(1)),
                    (Long) r.getObject(2),
                    (Long) r.getObject(3),
                    (Long) r.getObject(5),
                    (Integer) r.getObject(4),
                    Arrays.asList((Long[]) r.getArray(6).getArray()),
                    Arrays.asList((Long[]) r.getArray(7).getArray())),
            user);
    if (rows.isEmpty()) throw new Failure("ACCESS_DENIED", 403);
    return rows.getFirst();
  }

  public record Floor(long id, long org, String name, int number) {}

  public Floor floor(Scope s, Long requested) {
    Long id = requested == null ? s.home() : requested;
    if (id == null && s.root())
      id = db.queryForObject("select min(id) from enabled_floor", Long.class);
    var rows =
        db.query(
            "select id,organization_id,name,floor_number from enabled_floor where id=?",
            (r, n) -> new Floor(r.getLong(1), r.getLong(2), r.getString(3), r.getInt(4)),
            id);
    if (rows.isEmpty()) throw new Failure("FLOOR_NOT_FOUND", 404);
    var f = rows.getFirst();
    s.member(f.org());
    return f;
  }

  public void checkFloor(Scope s, long org, long id, boolean write) {
    s.require(floor(s, id).org() == org && (!write || s.manages(id)));
  }

  public void request(String id, long org, Long team) {
    db.queryForMap("select id from app_user where id=? for update", id);
    if (!db.queryForList("select 1 from membership where user_id=? and status='ACTIVE'", id)
        .isEmpty()) throw new Failure("MEMBERSHIP_ALREADY_ACTIVE", 409);
    if (db.update(
            """
 insert into membership(user_id,organization_id,team_id,status)
 select ?,id,?,'PENDING' from organization where id=? and enabled and (?::bigint is null or exists(select 1 from enabled_team where organization_id=? and id=?))
 on conflict(user_id) do update set organization_id=excluded.organization_id,team_id=excluded.team_id,status='PENDING',requested_at=now(),reason=null where membership.status<>'ACTIVE'
 """,
            id,
            team,
            org,
            team,
            org,
            team)
        == 0) throw new Failure("INVALID_MEMBERSHIP", 400);
  }

  static String code(String code) {
    if (code == null || !code.matches("[A-Za-z0-9_-]{1,40}"))
      throw new Failure("INVALID_ORGANIZATION_CODE", 400);
    return code.toUpperCase(Locale.ROOT);
  }
}
