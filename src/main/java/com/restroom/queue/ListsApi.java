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
public class ListsApi {
  private final Access access;
  private final JdbcTemplate db;

  public ListsApi(Access access) {
    this.access = access;
    db = access.db;
  }

  public record Page(List<Map<String, Object>> items, int page, int size, long total) {}

  private Page page(String sql, String order, int page, int size, Object... args) {
    if (page < 0 || size < 1 || size > 100) throw new Failure("INVALID_PAGE", 400);
    long total = db.queryForObject("select count(*) from (" + sql + ") filtered", Long.class, args);
    var items =
        db.query(
            sql + " order by " + order + " limit " + size + " offset " + ((long) page * size),
            ROW,
            args);

    return new Page(items, page, size, total);
  }

  static final org.springframework.jdbc.core.ColumnMapRowMapper ROW =
      new org.springframework.jdbc.core.ColumnMapRowMapper() {
        @Override
        protected Object getColumnValue(java.sql.ResultSet row, int index)
            throws java.sql.SQLException {
          var value = super.getColumnValue(row, index);
          return value instanceof java.sql.Array array ? array.getArray() : value;
        }
      };

  private Access.Scope admin(Authentication a) {
    var s = access.scope(a.getName());
    s.require(s.root() || !s.floors().isEmpty() || !s.teams().isEmpty());
    return s;
  }

  private static final String FILTER =
      """
 where (?::text is null or x.status=?) and (?::bigint is null or x.floor_id=?) and (?::bigint is null or x.team_id=?)
 and (? or exists(select 1 from floor_admin where floor_id=x.floor_id and user_id=?)
 or exists(select 1 from team_manager where team_id=x.team_id and user_id=?))
 """;

  @GetMapping("/organizations/{orgId}/members")
  public Page members(
      Authentication a,
      @PathVariable long orgId,
      @RequestParam(required = false) Long floorId,
      @RequestParam(required = false) Long teamId,
      @RequestParam(required = false) String status,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "20") int size) {
    var s = admin(a);
    s.member(orgId);
    return page(
        """
 select x.user_id "userId",u.first_name "firstName",u.last_name "lastName",u.username,x.organization_id "organizationId",
 x.team_id "teamId",x.name "teamName",x.floor_id "floorId",x.status,x.requested_at "requestedAt"
 from (select m.*,t.name,t.floor_id from membership m left join team t on t.id=m.team_id where m.organization_id=?) x
 join app_user u on u.id=x.user_id
 """
            + FILTER,
        "x.requested_at,x.user_id",
        page,
        size,
        orgId,
        status,
        status,
        floorId,
        floorId,
        teamId,
        teamId,
        s.root(),
        s.user(),
        s.user());
  }

  @GetMapping("/admin/reservations")
  public Page reservations(
      Authentication a,
      @RequestParam(required = false) Long floorId,
      @RequestParam(required = false) Long teamId,
      @RequestParam(defaultValue = "IN_USE") String status,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "20") int size) {
    var s = admin(a);
    return page(
        """
 select x.id,x.ticket_number "ticketNumber",x.user_id "userId",x.restroom_id "restroomId",x.preference "restroomPreference",x.status,
 x.queue_sequence "queueSequence",x.estimated_duration_minutes "estimatedDurationMinutes",x.created_at "createdAt",x.ready_at "readyAt",x.expires_at "expiresAt",
 x.started_at "startedAt",x.estimated_end_at "estimatedEndAt",x.completed_at "completedAt",x.canceled_at "canceledAt",x.actual_duration_seconds "actualDurationSeconds",x.version,
 x.organization_id "organizationId",x.floor_id "floorId",x.requested_restroom_id "requestedRestroomId",x.team_id "teamId",t.name "teamName",
 u.first_name "userFirstName",u.last_name "userLastName",r.name "restroomName"
 from reservation x join app_user u on u.id=x.user_id left join team t on t.id=x.team_id left join restroom r on r.id=x.restroom_id
 """
            + FILTER,
        "x.started_at,x.queue_sequence",
        page,
        size,
        status,
        status,
        floorId,
        floorId,
        teamId,
        teamId,
        s.root(),
        s.user(),
        s.user());
  }

  @GetMapping("/admin/tickets")
  public Page tickets(
      Authentication a,
      @RequestParam(required = false) String status,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "20") int size) {
    var s = admin(a);
    s.require(s.root());
    return page(
        """
 select t.id,t.name,t.code,t.status,t.reason,t.created_at "createdAt",t.resolved_at "resolvedAt",t.organization_id "organizationId",u.id "requesterUserId",concat_ws(' ',u.first_name,u.last_name) "requesterName"
 from ticket t join app_user u on t.requester_user_id=u.id where (?::text is null or t.status=?)
 """,
        "t.created_at,t.id",
        page,
        size,
        status,
        status);
  }

  public record Feedback(
      @Min(1) @Max(5) Integer rating,
      @Size(max = 20) List<@NotBlank @Size(max = 60) String> issueCategories,
      @Size(max = 500) String comment) {}

  @PostMapping("/reservations/{id}/feedback")
  public Feedback submit(
      Authentication a, @PathVariable String id, @Valid @RequestBody Feedback body) {
    var issues = body.issueCategories() == null ? List.<String>of() : body.issueCategories();
    if (issues.isEmpty()
        && body.rating() == null
        && (body.comment() == null || body.comment().isBlank()))
      throw new Failure("INVALID_FEEDBACK", 400);
    if (db.update(
            """
 insert into feedback(reservation_id,rating,issue_categories,comment)
 select id,?,?::text[],? from reservation where id=? and user_id=? and status='COMPLETED' on conflict do nothing
 """,
            body.rating(),
            issues.toArray(String[]::new),
            body.comment(),
            id,
            a.getName())
        == 0) throw new Failure("INVALID_RESERVATION_STATE", 409);
    return body;
  }

  private static final String REPORT =
      """
 select f.reservation_id "reservationId",f.rating,f.issue_categories "issueCategories",f.comment,f.created_at "createdAt",r.floor_id "floorId",r.restroom_id "restroomId"
 from feedback f join reservation r on r.id=f.reservation_id
 where (? or exists(select 1 from floor_admin where floor_id=r.floor_id and user_id=?))
 """;

  @GetMapping("/reservations/{id}/feedback")
  public Map<String, Object> ownFeedback(Authentication a, @PathVariable String id) {
    var rows =
        db.query(
            """
 select f.reservation_id "reservationId",f.rating,f.issue_categories "issueCategories",f.comment,f.created_at "createdAt"
 from feedback f join reservation r on r.id=f.reservation_id where r.id=? and r.user_id=?
 """,
            ROW,
            id,
            a.getName());
    if (rows.isEmpty()) throw new Failure("FEEDBACK_NOT_FOUND", 404);
    return rows.getFirst();
  }

  @GetMapping("/admin/feedback")
  public Page feedback(
      Authentication a,
      @RequestParam(required = false) Long floorId,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "20") int size) {
    var s = admin(a);
    s.require(s.root() || !s.floors().isEmpty());
    return page(
        REPORT + " and (?::bigint is null or r.floor_id=?)",
        "f.created_at desc,f.reservation_id",
        page,
        size,
        s.root(),
        s.user(),
        floorId,
        floorId);
  }

  @GetMapping("/admin/feedback/{id}")
  public Object feedbackById(Authentication a, @PathVariable String id) {
    var s = admin(a);
    var rows = db.query(REPORT + " and f.reservation_id=?", ROW, s.root(), s.user(), id);
    if (rows.isEmpty()) throw new Failure("FEEDBACK_NOT_FOUND", 404);

    return rows.getFirst();
  }
}
