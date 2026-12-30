package com.restroom.queue;

import com.restroom.queue.dashboard.DashboardService;
import com.restroom.queue.notification.EventHub;
import com.restroom.queue.reservation.*;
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
public class RestroomApi {
  private final QueueStore store;
  private final QueueService queue;
  private final DashboardService dashboard;
  private final EventHub events;
  private final JdbcTemplate db;

  public RestroomApi(
      QueueStore store, QueueService queue, DashboardService dashboard, EventHub events) {
    this.store = store;
    this.queue = queue;
    this.dashboard = dashboard;
    this.events = events;
    db = store.jdbc();
  }

  public record Room(
      @NotNull Long floorId,
      Long teamId,
      @NotBlank @Size(max = 100) String name,
      @NotNull Integer locationNumber,
      @Size(max = 500) String locationDescription,
      @NotNull Types.RestroomType restroomType,
      boolean accessible,
      Boolean enabled) {}

  private static final String ROOMS =
      """
 select id "restroomId",organization_id "organizationId",floor_id "floorId",team_id "teamId",(select t.name from team t where t.id=restroom.team_id) "teamName",name,location_number "locationNumber",
 location_description "locationDescription",restroom_type "restroomType",status "restroomStatus",accessible,enabled from restroom where organization_id=?
 """;

  @GetMapping("/organizations/{orgId}/restrooms/{restroomId}")
  public Map<String, Object> get(
      Authentication a, @PathVariable long orgId, @PathVariable long restroomId) {
    var s = store.access().scope(a.getName());
    s.member(orgId);
    var rows = db.queryForList(ROOMS + " and id=?", orgId, restroomId);
    if (rows.isEmpty()) throw new Failure("RESTROOM_NOT_FOUND", 404);
    var r = rows.getFirst();
    s.require(
        s.manages((Long) r.get("floorId"))
            || s.visible((Long) r.get("teamId"))
                && !db.queryForList("select 1 from enabled_restroom where id=?", restroomId)
                    .isEmpty());
    return r;
  }

  @GetMapping("/organizations/{orgId}/restrooms")
  public Object list(
      Authentication a, @PathVariable long orgId, @RequestParam(required = false) Long floorId) {
    var s = store.access().scope(a.getName());
    s.member(orgId);
    return db.queryForList(
        ROOMS
            + " and (?::bigint is null or floor_id=?) and (? or floor_id in(select floor_id from floor_admin where user_id=?) or (id in(select id from enabled_restroom) and (team_id is null or team_id=?))) order by id",
        orgId,
        floorId,
        floorId,
        s.root(),
        s.user(),
        s.team());
  }

  @PostMapping("/organizations/{orgId}/restrooms")
  public Object create(Authentication a, @PathVariable long orgId, @Valid @RequestBody Room body) {
    return save(a, orgId, null, body);
  }

  @PutMapping("/organizations/{orgId}/restrooms/{restroomId}")
  public Object update(
      Authentication a,
      @PathVariable long orgId,
      @PathVariable long restroomId,
      @Valid @RequestBody Room body) {
    return save(a, orgId, restroomId, body);
  }

  private Object save(Authentication a, long org, Long id, Room r) {
    var s = store.access().scope(a.getName());
    store.access().checkFloor(s, org, r.floorId(), true);
    store.lock(r.floorId());
    if (r.teamId() != null
        && db.queryForList(
                "select 1 from enabled_team where floor_id=? and id=?", r.floorId(), r.teamId())
            .isEmpty()) throw new Failure("INVALID_TEAM", 400);
    boolean enabled = !Boolean.FALSE.equals(r.enabled());
    if (id == null)
      id =
          db.queryForObject(
              "insert into restroom(organization_id,floor_id,team_id,name,location_number,location_description,restroom_type,accessible,enabled) values(?,?,?,?,?,?,?,?,?) returning id",
              Long.class,
              org,
              r.floorId(),
              r.teamId(),
              r.name(),
              r.locationNumber(),
              r.locationDescription(),
              r.restroomType().name(),
              r.accessible(),
              enabled);
    else {
      var old = get(a, org, id);
      s.require(r.floorId().equals(old.get("floorId")));
      if (!db.queryForList(
              "select 1 from reservation where (restroom_id=? or requested_restroom_id=?) and status in ('READY','IN_USE','WAITING')",
              id,
              id)
          .isEmpty()) throw new Failure("MAINTENANCE_CONFLICT", 409);
      db.update(
          "update restroom set team_id=?,name=?,location_number=?,location_description=?,restroom_type=?,accessible=?,enabled=?,updated_at=now(),version=version+1 where id=?",
          r.teamId(),
          r.name(),
          r.locationNumber(),
          r.locationDescription(),
          r.restroomType().name(),
          r.accessible(),
          enabled,
          id);
    }
    queue.allocate(r.floorId());
    events.afterCommit(
        "DASHBOARD_UPDATED", null, r.floorId(), null, Map.of("resyncRequired", true));
    return get(a, org, id);
  }

  @PatchMapping("/organizations/{orgId}/restrooms/{restroomId}/status")
  public Object status(
      Authentication a,
      @PathVariable long orgId,
      @PathVariable long restroomId,
      @Valid @RequestBody QueueApi.Maintenance body) {
    get(a, orgId, restroomId);
    queue.maintenance(a.getName(), restroomId, body.status());
    return get(a, orgId, restroomId);
  }

  public record Recommendation(
      long restroomId,
      String name,
      long organizationId,
      long floorId,
      String floorName,
      int floorNumber,
      Long teamId,
      int locationNumber,
      String locationDescription,
      boolean accessible,
      String restroomType,
      String restroomStatus,
      Long estimatedWaitingSeconds,
      boolean waitingTimeUncertain,
      boolean sameFloor) {}

  public record Nearest(
      java.time.Instant serverTime,
      long sourceFloorId,
      Integer sourceUnitNumber,
      List<Recommendation> available,
      List<Recommendation> alternatives) {}

  @Transactional(
      readOnly = true,
      isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
  @GetMapping("/restrooms/nearest")
  @io.swagger.v3.oas.annotations.Operation(
      summary =
          "Ordered room array by default. Set grouped=true for serverTime, sourceFloorId, sourceUnitNumber, available and alternatives.")
  public Object findNearest(
      Authentication a,
      @RequestParam(defaultValue = "false") boolean grouped,
      @RequestParam(required = false) Long floorId,
      @RequestParam(required = false) Integer locationNumber,
      @RequestParam(defaultValue = "ANY") Types.RestroomPreference restroomPreference) {
    var s = store.access().scope(a.getName());
    var home = store.access().floor(s, floorId);
    var items = recommendations(s, home, locationNumber, restroomPreference);
    if (!grouped) return items;
    var groups =
        items.stream()
            .collect(
                java.util.stream.Collectors.partitioningBy(
                    r -> "AVAILABLE".equals(r.restroomStatus())));
    return new Nearest(
        java.time.Instant.now(),
        home.id(),
        locationNumber != null ? locationNumber : s.unit(),
        groups.get(true),
        groups.get(false));
  }

  @Transactional(
      readOnly = true,
      isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
  public List<Recommendation> nearest(
      Authentication a,
      @RequestParam(required = false) Long floorId,
      @RequestParam(required = false) Integer locationNumber,
      @RequestParam(defaultValue = "ANY") Types.RestroomPreference restroomPreference) {
    var s = store.access().scope(a.getName());
    var home = store.access().floor(s, floorId);
    return recommendations(s, home, locationNumber, restroomPreference);
  }

  private List<Recommendation> recommendations(
      Access.Scope s,
      Access.Floor home,
      Integer locationNumber,
      Types.RestroomPreference restroomPreference) {
    int unit = locationNumber != null ? locationNumber : Objects.requireNonNullElse(s.unit(), 0);
    List<Recommendation> result = new ArrayList<>();
    var rows =
        db.queryForList(
            """
 select r.*,f.name floor_name,f.floor_number from enabled_restroom r join floor f on r.floor_id=f.id
 where r.organization_id=? and r.enabled and (r.team_id is null or r.team_id=?)
 and r.status not in ('CLEANING','OUT_OF_SERVICE') order by r.id
 """,
            home.org(),
            s.team());
    var estimates = dashboard.estimates(home.org(), rows);
    for (var r : rows) {
      String type = (String) r.get("restroom_type");
      if (restroomPreference != Types.RestroomPreference.ANY
          && !restroomPreference.name().equals(type)) continue;
      long id = (Long) r.get("id");
      Long eta = estimates.get(id);
      result.add(
          new Recommendation(
              id,
              (String) r.get("name"),
              home.org(),
              (Long) r.get("floor_id"),
              (String) r.get("floor_name"),
              (int) r.get("floor_number"),
              (Long) r.get("team_id"),
              (int) r.get("location_number"),
              (String) r.get("location_description"),
              (boolean) r.get("accessible"),
              type,
              (String) r.get("status"),
              eta,
              eta == null,
              (Long) r.get("floor_id") == home.id()));
    }
    result.sort(
        Comparator.comparing((Recommendation r) -> !"AVAILABLE".equals(r.restroomStatus()))
            .thenComparing(r -> r.floorId() != home.id())
            .thenComparingLong(r -> Math.abs((long) r.floorNumber() - home.number()))
            .thenComparingLong(r -> Math.abs((long) r.locationNumber() - unit)));
    return result;
  }
}
