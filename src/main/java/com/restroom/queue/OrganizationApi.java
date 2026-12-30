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
  private final com.restroom.queue.notification.EventHub events;
  private final Access access;
  private final JdbcTemplate db;

  public OrganizationApi(Access access, com.restroom.queue.notification.EventHub events) {
    this.events = events;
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
  public List<Map<String, Object>> organizations(
      Authentication a, @RequestParam(defaultValue = "") String search) {
    return db.queryForList(
        """
 select id,name,code,description,enabled from organization
 where (enabled or ?) and (strpos(lower(name),lower(?))>0 or strpos(lower(code),lower(?))>0)
 order by name,id
 """,
        access.scope(a.getName()).root(),
        search.trim(),
        search.trim());
  }

  @GetMapping("/organizations/{orgId}/floors")
  public Object floors(Authentication a, @PathVariable long orgId) {
    directory(a, orgId);
    return db.queryForList(
        "select id,name,organization_id as \"organizationId\",enabled,floor_number as \"floorNumber\" from floor where organization_id=? order by floor_number",
        orgId);
  }

  private Access.Scope directory(Authentication a, long org) {
    var s = access.scope(a.getName());
    if (s.org() != null) s.member(org);
    return s;
  }

  @GetMapping("/organizations/{orgId}/teams")
  public Object teams(
      Authentication a, @PathVariable long orgId, @RequestParam(required = false) Long floorId) {
    var scope = directory(a, orgId);
    return db.queryForList(
        TEAMS + " and (?::bigint is null or floor_id=?) order by name,id",
        scope.root() || scope.org() != null,
        orgId,
        floorId,
        floorId);
  }

  private static final String TEAMS =
      """
 select t.id,t.name,t.organization_id "organizationId",t.floor_id "floorId",t.unit_number "unitNumber",t.enabled,
 case when ? then (select min(m.user_id) from team_manager m where m.team_id=t.id) end "managerUserId"
 from team t where t.organization_id=?
 """;

  @GetMapping("/organizations/{orgId}/teams/{teamId}")
  public Map<String, Object> team(
      Authentication a, @PathVariable long orgId, @PathVariable long teamId) {
    access.scope(a.getName()).member(orgId);
    return one(TEAMS + " and id=?", "TEAM_NOT_FOUND", true, orgId, teamId);
  }

  private Map<String, Object> one(String sql, String code, Object... args) {
    var rows = db.queryForList(sql, args);
    if (rows.isEmpty()) throw new Failure(code, 404);
    return rows.getFirst();
  }

  private void lockFloor(long org, long floor) {
    one(
        "select id from floor where organization_id=? and id=? for update",
        "FLOOR_NOT_FOUND",
        org,
        floor);
  }

  private void checkNumber(long floor, int unit, long except) {
    if (!db.queryForList(
            "select 1 from team where floor_id=? and unit_number=? and id<>?", floor, unit, except)
        .isEmpty()) throw new Failure("DUPLICATE_UNIT_NUMBER", 409);
  }

  private void changed(long floor) {
    events.afterCommit("DASHBOARD_UPDATED", null, floor, null, Map.of("resyncRequired", true));
  }

  private void checkIdle(long floor, Long team) {
    var states =
        db.queryForList(
            """
 select status from reservation where floor_id=? and status in ('WAITING','READY','IN_USE')
 and (?::bigint is null or team_id=?)
 """,
            String.class,
            floor,
            team,
            team);
    if (states.contains("IN_USE")) throw new Failure("RESTROOM_IN_USE", 409);
    if (!states.isEmpty()) throw new Failure("MAINTENANCE_CONFLICT", 409);
  }

  private String name(String value) {
    if (value != null && value.isBlank()) throw new Failure("INVALID_NAME", 400);
    return value == null ? null : value.trim();
  }

  public record TeamPatch(@Size(max = 100) String name, Integer unitNumber, Boolean enabled) {}

  @PatchMapping("/organizations/{orgId}/teams/{teamId}")
  public Map<String, Object> editTeam(
      Authentication a,
      @PathVariable long orgId,
      @PathVariable long teamId,
      @Valid @RequestBody TeamPatch body) {
    long floor = (Long) team(a, orgId, teamId).get("floorId");
    lockFloor(orgId, floor);
    var s = access.scope(a.getName());
    s.require(s.manages(floor) || s.managesTeam(teamId));
    if (Boolean.FALSE.equals(body.enabled())) checkIdle(floor, teamId);
    if (body.unitNumber() != null) checkNumber(floor, body.unitNumber(), teamId);
    db.update(
        "update team set name=coalesce(?,name),unit_number=coalesce(?,unit_number),enabled=coalesce(?,enabled) where id=? and organization_id=?",
        name(body.name()),
        body.unitNumber(),
        body.enabled(),
        teamId,
        orgId);
    changed(floor);
    return team(a, orgId, teamId);
  }

  public record FloorPatch(@Size(max = 100) String name, Integer floorNumber, Boolean enabled) {}

  @PatchMapping("/organizations/{orgId}/floors/{floorId}")
  public Map<String, Object> editFloor(
      Authentication a,
      @PathVariable long orgId,
      @PathVariable long floorId,
      @Valid @RequestBody FloorPatch body) {
    root(a);
    lockFloor(orgId, floorId);
    if (Boolean.FALSE.equals(body.enabled())) checkIdle(floorId, null);
    try {
      var updated =
          db.queryForMap(
              """
 update floor set name=coalesce(?,name),floor_number=coalesce(?,floor_number),enabled=coalesce(?,enabled)
 where id=? and organization_id=? returning id,organization_id "organizationId",name,floor_number "floorNumber",enabled
 """,
              name(body.name()),
              body.floorNumber(),
              body.enabled(),
              floorId,
              orgId);
      changed(floorId);
      return updated;
    } catch (org.springframework.dao.DuplicateKeyException e) {
      throw new Failure("DUPLICATE_FLOOR_NUMBER", 409);
    }
  }

  public static class OrganizationPatch {
    @Size(max = 100)
    public String name;

    public Boolean enabled;

    @Size(max = 1000)
    private String description;

    private boolean supplied;

    public void setDescription(String description) {
      this.description = description;
      supplied = true;
    }
  }

  @PatchMapping("/admin/organizations/{orgId}")
  public Map<String, Object> editOrg(
      Authentication a, @PathVariable long orgId, @Valid @RequestBody OrganizationPatch body) {
    root(a);
    one("select id from organization where id=? for update", "ORGANIZATION_NOT_FOUND", orgId);
    var ids =
        db.queryForList(
            "select id from floor where organization_id=? order by id for update",
            Long.class,
            orgId);
    if (Boolean.FALSE.equals(body.enabled)) for (long id : ids) checkIdle(id, null);
    var result =
        db.queryForMap(
            """
 update organization set name=coalesce(?,name),description=case when ? then ? else description end,
 enabled=coalesce(?,enabled) where id=? returning id,name,code,description,enabled
 """,
            name(body.name),
            body.supplied,
            body.description,
            body.enabled,
            orgId);
    ids.forEach(this::changed);
    return result;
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

  @GetMapping("/tickets/me")
  public List<Map<String, Object>> mine(Authentication a) {
    return db.queryForList(
        """
 select id,status,name,code,created_at "createdAt",resolved_at "resolvedAt",organization_id "organizationId",reason
 from ticket where requester_user_id=? order by created_at desc,id desc
 """,
        a.getName());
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
    Long organizationId = null;
    if (approve) {
      var org = insert(new Organization((String) t.get("name"), (String) t.get("code")));
      organizationId = (Long) org.get("id");
      db.update(
          "insert into membership(user_id,organization_id,status) values(?,?,'ACTIVE') on conflict(user_id) do update set organization_id=excluded.organization_id,status='ACTIVE',team_id=null,reason=null where membership.status<>'ACTIVE'",
          t.get("requester_user_id"),
          org.get("id"));
    }
    return db.queryForMap(
        "update ticket set status=?,reason=?,organization_id=?,resolved_at=now() where id=? returning id,status,reason,resolved_at as \"resolvedAt\",organization_id as \"organizationId\"",
        approve ? "APPROVED" : "REJECTED",
        body == null ? null : body.reason(),
        organizationId,
        id);
  }

  @PostMapping("/organizations/{orgId}/floors")
  public Object createFloor(
      Authentication a, @PathVariable long orgId, @Valid @RequestBody Floor body) {
    root(a);
    var rows =
        db.queryForList(
            "insert into floor(organization_id,name,floor_number) values(?,?,?) on conflict do nothing returning id,name,organization_id as \"organizationId\",enabled,floor_number as \"floorNumber\"",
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
    lockFloor(orgId, body.floorId());
    access.checkFloor(s, orgId, body.floorId(), false);
    checkNumber(body.floorId(), body.unitNumber(), -1);
    var team =
        db.queryForMap(
            "insert into team(organization_id,floor_id,name,unit_number) values(?,?,?,?) returning id,name,floor_id as \"floorId\",unit_number as \"unitNumber\"",
            orgId,
            body.floorId(),
            body.name(),
            body.unitNumber());
    db.update("insert into team_manager values(?,?,?)", orgId, team.get("id"), a.getName());
    return team(a, orgId, (Long) team.get("id"));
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
    if (decision.equals("approve")
        && db.queryForList(
                """
 select 1 from organization o where o.id=? and o.enabled and
 (?::bigint is null or exists(select 1 from enabled_team t where t.id=? and t.organization_id=o.id))
 """,
                orgId,
                m.get("team_id"),
                m.get("team_id"))
            .isEmpty()) throw new Failure("INVALID_MEMBERSHIP", 409);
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
              "insert into floor_assignment(organization_id,floor_id,user_id) select m.organization_id,?,u.id from membership m join app_user u on u.id=m.user_id where m.organization_id=? and m.status='ACTIVE' and u.enabled=1 and u.id=? on conflict(floor_id,user_id) do update set active=true",
              floorId,
              orgId,
              id)
          == 0) throw new Failure("INVALID_FLOOR_ADMIN", 400);
    return admins(a, orgId, floorId);
  }
}
