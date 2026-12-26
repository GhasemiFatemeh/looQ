package com.restroom.queue;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@Transactional
@RequestMapping("/api/v1")
public class OrganizationApi {
  private final Access access;
  private final JdbcTemplate db;

  public OrganizationApi(Access access) {
    this.access = access;
    db = access.db;
  }

  void root(Authentication a) {
    var s = access.scope(a.getName());
    s.require(s.root());
  }

  public record Organization(@NotBlank @Size(max = 100) String name, String code) {}

  public record Floor(@NotBlank @Size(max = 100) String name, @NotNull Integer floorNumber) {}

  public record Team(
      @NotBlank @Size(max = 100) String name, @NotNull Long floorId, @NotNull Integer unitNumber) {}

  public record Join(Long teamId) {}

  public record Decision(@Size(max = 500) String reason) {}

  public record Admins(@NotNull List<@NotBlank String> userIds) {}

  public record Admin(String userId, String firstName, String lastName, String username) {}

  @GetMapping("/organizations")
  public Object organizations() {
    return db.queryForList("select id,name from organization order by name");
  }

  @GetMapping("/organizations/{orgId}/floors")
  public Object floors(Authentication a, @PathVariable long orgId) {
    directory(a, orgId);
    return db.queryForList(
        "select id,name,floor_number as \"floorNumber\" from floor where organization_id=? order by floor_number",
        orgId);
  }

  private void directory(Authentication a, long org) {
    var s = access.scope(a.getName());
    if (s.org() != null) s.member(org);
  }

  @GetMapping("/organizations/{orgId}/teams")
  public Object teams(
      Authentication a, @PathVariable long orgId, @RequestParam(required = false) Long floorId) {
    directory(a, orgId);
    return db.queryForList(
        "select id,name,floor_id as \"floorId\",unit_number as \"unitNumber\" from team where organization_id=? and (?::bigint is null or floor_id=?) order by name",
        orgId,
        floorId,
        floorId);
  }

  @PostMapping("/organizations")
  public Object create(Authentication a, @Valid @RequestBody Organization body) {
    root(a);
    return insert(body);
  }

  Map<String, Object> insert(Organization body) {
    var rows =
        db.queryForList(
            "insert into organization(name,code) values(?,?) on conflict do nothing returning *",
            body.name(),
            Access.code(body.code()));
    if (rows.isEmpty()) throw new Failure("DUPLICATE_ORGANIZATION_CODE", 409);
    return rows.getFirst();
  }

  @PostMapping("/tickets")
  public Object ticket(Authentication a, @Valid @RequestBody Organization body) {
    return db.queryForMap(
        "insert into ticket(requester_user_id,name,code) values(?,?,?) returning id,status,name,code",
        a.getName(),
        body.name(),
        Access.code(body.code()));
  }

  @PostMapping("/admin/tickets/{id}/{decision:approve|reject}")
  public Object resolve(
      Authentication a,
      @PathVariable long id,
      @PathVariable String decision,
      @Valid @RequestBody(required = false) Decision body) {
    root(a);
    var rows = db.queryForList("select * from ticket where id=? for update", id);
    if (rows.isEmpty()) throw new Failure("TICKET_NOT_FOUND", 404);
    var t = rows.getFirst();
    if (!"PENDING".equals(t.get("status"))) throw new Failure("TICKET_ALREADY_RESOLVED", 409);
    boolean approve = decision.equals("approve");
    if (approve) {
      var org = insert(new Organization((String) t.get("name"), (String) t.get("code")));
      db.update(
          "insert into membership(user_id,organization_id,status) values(?,?,'ACTIVE') on conflict(user_id) do update set organization_id=excluded.organization_id,status='ACTIVE',team_id=null,reason=null where membership.status<>'ACTIVE'",
          t.get("requester_user_id"),
          org.get("id"));
    }
    return db.queryForMap(
        "update ticket set status=?,reason=? where id=? returning id,status,reason",
        approve ? "APPROVED" : "REJECTED",
        body == null ? null : body.reason(),
        id);
  }

  @PostMapping("/organizations/{orgId}/floors")
  public Object createFloor(
      Authentication a, @PathVariable long orgId, @Valid @RequestBody Floor body) {
    root(a);
    var rows =
        db.queryForList(
            "insert into floor(organization_id,name,floor_number) values(?,?,?) on conflict do nothing returning id,name,floor_number as \"floorNumber\"",
            orgId,
            body.name(),
            body.floorNumber());
    if (rows.isEmpty()) throw new Failure("DUPLICATE_FLOOR_NUMBER", 409);
    return rows.getFirst();
  }

  @PostMapping("/organizations/{orgId}/teams")
  public Object createTeam(
      Authentication a, @PathVariable long orgId, @Valid @RequestBody Team body) {
    var s = access.scope(a.getName());
    s.require(Objects.equals(s.org(), orgId));
    access.checkFloor(s, orgId, body.floorId(), false);
    var team =
        db.queryForMap(
            "insert into team(organization_id,floor_id,name,unit_number) values(?,?,?,?) returning id,name,floor_id as \"floorId\",unit_number as \"unitNumber\"",
            orgId,
            body.floorId(),
            body.name(),
            body.unitNumber());
    db.update("insert into team_manager values(?,?,?)", orgId, team.get("id"), a.getName());
    return team;
  }

  @PostMapping("/organizations/{orgId}/members")
  public void join(Authentication a, @PathVariable long orgId, @RequestBody Join body) {
    access.request(a.getName(), orgId, body.teamId());
  }

  @PostMapping("/organizations/{orgId}/members/{userId}/{decision:approve|reject}")
  public void decide(
      Authentication a,
      @PathVariable long orgId,
      @PathVariable String userId,
      @PathVariable String decision,
      @Valid @RequestBody(required = false) Decision body) {
    var s = access.scope(a.getName());
    s.member(orgId);
    var rows =
        db.queryForList(
            "select m.status,m.team_id,t.floor_id from membership m left join team t on t.id=m.team_id where m.user_id=? and m.organization_id=? for update of m",
            userId,
            orgId);
    if (rows.isEmpty()) throw new Failure("MEMBERSHIP_NOT_FOUND", 404);
    var m = rows.getFirst();
    s.require(
        s.root()
            || m.get("team_id") != null
                && (s.manages((Long) m.get("floor_id")) || s.managesTeam((Long) m.get("team_id"))));
    if (!"PENDING".equals(m.get("status"))) throw new Failure("MEMBERSHIP_ALREADY_RESOLVED", 409);
    db.update(
        "update membership set status=?,reason=? where user_id=?",
        decision.equals("approve") ? "ACTIVE" : "REJECTED",
        body == null ? null : body.reason(),
        userId);
  }

  @GetMapping("/organizations/{orgId}/floors/{floorId}/admins")
  public List<Admin> admins(
      Authentication a, @PathVariable long orgId, @PathVariable long floorId) {
    var s = access.scope(a.getName());
    access.checkFloor(s, orgId, floorId, true);
    return db.query(
        "select u.id,u.first_name,u.last_name,u.username from floor_admin x join app_user u on u.id=x.user_id where x.floor_id=? order by u.username",
        (r, n) -> new Admin(r.getString(1), r.getString(2), r.getString(3), r.getString(4)),
        floorId);
  }

  @PutMapping("/organizations/{orgId}/floors/{floorId}/admins")
  public List<Admin> replace(
      Authentication a,
      @PathVariable long orgId,
      @PathVariable long floorId,
      @Valid @RequestBody Admins body) {
    root(a);
    access.checkFloor(access.scope(a.getName()), orgId, floorId, true);
    db.queryForMap("select id from floor where id=? for update", floorId);
    db.update("update floor_assignment set active=false where floor_id=?", floorId);
    for (String id : new LinkedHashSet<>(body.userIds()))
      if (db.update(
              "insert into floor_assignment(organization_id,floor_id,user_id) select m.organization_id,?,u.id from membership m join app_user u on u.id=m.user_id where m.organization_id=? and m.status='ACTIVE' and u.enabled=1 and u.id=?",
              floorId,
              orgId,
              id)
          == 0) throw new Failure("INVALID_FLOOR_ADMIN", 400);
    return admins(a, orgId, floorId);
  }
}
