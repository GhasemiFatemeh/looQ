package com.restroom.queue.reservation;

import com.restroom.queue.Failure;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.*;
import org.springframework.stereotype.Repository;

@Repository
public class QueueStore {
  private final JdbcTemplate db;

  public JdbcTemplate jdbc() {
    return db;
  }

  private final com.restroom.queue.restroom.RestroomRepository rooms;

  public QueueStore(JdbcTemplate db, com.restroom.queue.restroom.RestroomRepository rooms) {
    this.db = db;
    this.rooms = rooms;
  }

  public static Instant instant(ResultSet r, String c) throws SQLException {
    var t = r.getObject(c, OffsetDateTime.class);
    return t == null ? null : t.toInstant();
  }

  public static OffsetDateTime time(Instant t) {
    return t == null ? null : t.atOffset(ZoneOffset.UTC);
  }

  public static final RowMapper<ReservationView> MAPPER =
      (r, n) ->
          new ReservationView(
              r.getString("id"),
              r.getString("ticket_number"),
              r.getString("user_id"),
              r.getObject("restroom_id") == null ? null : r.getLong("restroom_id"),
              r.getString("preference"),
              r.getString("status"),
              r.getLong("queue_sequence"),
              r.getInt("estimated_duration_minutes"),
              instant(r, "created_at"),
              instant(r, "ready_at"),
              instant(r, "expires_at"),
              instant(r, "started_at"),
              instant(r, "estimated_end_at"),
              instant(r, "completed_at"),
              instant(r, "canceled_at"),
              r.getObject("actual_duration_seconds") == null
                  ? null
                  : r.getLong("actual_duration_seconds"),
              r.getLong("version"));

  public void lock() {
    rooms.lockAll();
  }

  public ReservationView get(String id) {
    var r = db.query("select * from reservation where id=?", MAPPER, id);
    if (r.isEmpty()) throw new Failure("RESERVATION_NOT_FOUND", 404);
    return r.getFirst();
  }

  public List<ReservationView> active() {
    return db.query(
        "select * from reservation where status in ('WAITING','READY','IN_USE') order by queue_sequence",
        MAPPER);
  }

  public List<ReservationView> waiting() {
    return db.query(
        "select * from reservation where status='WAITING' order by queue_sequence", MAPPER);
  }

  public ReservationView own(String id, String user) {
    var r = get(id);
    if (!r.userId().equals(user)) throw new Failure("RESERVATION_ACCESS_DENIED", 403);
    return r;
  }

  public void admin(String user) {
    int administrators =
        db.queryForObject(
            "select count(*) from app_user where id=? and role='ADMIN' and enabled=1",
            Integer.class,
            user);
    if (administrators != 1) throw new Failure("ACCESS_DENIED", 403);
  }

  public long seq(String name) {
    if (!Set.of("ticket_seq", "queue_seq").contains(name))
      throw new IllegalArgumentException("Unknown queue sequence");
    return db.queryForObject("select " + name + ".nextval from dual", Long.class);
  }
}
