package com.restroom.queue.reservation;

import static com.restroom.queue.reservation.QueueStore.time;

import com.restroom.queue.Failure;
import com.restroom.queue.notification.EventHub;
import com.restroom.queue.notification.sms.TurnSms;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class QueueService {
  private final QueueStore store;
  private final QueueProperties config;
  private final Clock clock;
  private final EventHub events;
  private final TurnSms sms;
  private final org.springframework.transaction.support.TransactionTemplate transactions;

  public QueueService(
      QueueStore store,
      QueueProperties config,
      Clock clock,
      EventHub events,
      TurnSms sms,
      org.springframework.transaction.support.TransactionTemplate transactions) {
    this.store = store;
    this.config = config;
    this.clock = clock;
    this.events = events;
    this.sms = sms;
    this.transactions = transactions;
  }

  void event(String name, ReservationView r) {
    events.afterCommit(
        name,
        r.userId(),
        r.floorId(),
        null,
        Map.of("reservationId", r.id(), "ticketNumber", r.ticketNumber()));
  }

  void checkTransition(ReservationView r, String status, boolean maintenance) {
    if (!Types.allowed(
        Types.ReservationStatus.valueOf(r.status()),
        Types.ReservationStatus.valueOf(status),
        maintenance)) throw new Failure("INVALID_RESERVATION_STATE", 409);
  }

  void transition(ReservationView r, String status, boolean maintenance) {
    checkTransition(r, status, maintenance);
    store
        .jdbc()
        .update("update reservation set status=?,version=version+1 where id=?", status, r.id());
  }

  void room(long id, String status) {
    store
        .jdbc()
        .update(
            "update restroom set status=?,version=version+1,updated_at=? where id=?",
            status,
            time(clock.instant()),
            id);
  }

  // All writers serialize on the floor, including when no rooms exist yet.
  @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
  public void allocate(long floor) {
    Map<Long, Long> dedicated = new HashMap<>();
    var available =
        store
            .jdbc()
            .query(
                "select id,restroom_type,team_id from enabled_restroom where floor_id=? and status='AVAILABLE' order by id",
                (row, n) -> {
                  dedicated.put(row.getLong(1), (Long) row.getObject(3));
                  return new AllocationPolicy.AvailableRoom(row.getLong(1), row.getString(2));
                },
                floor);
    var waiting =
        store
            .jdbc()
            .query(
                """
 select r.* from reservation r join app_user u on u.id=r.user_id and u.enabled=1
 join membership m on m.user_id=u.id and m.status='ACTIVE' and (r.team_id is null or m.team_id=r.team_id)
 where r.floor_id=? and r.status='WAITING' order by queue_sequence
 """,
                QueueStore.MAPPER,
                floor);
    for (int index = 0; index < waiting.size() && !available.isEmpty(); index++) {
      var reservation = waiting.get(index);
      var following =
          waiting.subList(index + 1, waiting.size()).stream()
              .map(ReservationView::restroomPreference)
              .toList();
      var selected =
          AllocationPolicy.choose(
              reservation.restroomPreference(),
              available.stream()
                  .filter(
                      room ->
                          (reservation.requestedRestroomId() == null
                                  || reservation.requestedRestroomId() == room.id())
                              && (dedicated.get(room.id()) == null
                                  || dedicated.get(room.id()).equals(reservation.teamId())))
                  .toList(),
              following);
      if (selected.isEmpty()) continue;
      var selectedRoom = selected.orElseThrow();
      markReady(reservation, selectedRoom.id());
      available.remove(selectedRoom);
    }
  }

  private void markReady(ReservationView reservation, long roomId) {
    Instant readyAt = clock.instant();
    checkTransition(reservation, "READY", false);
    store
        .jdbc()
        .update(
            "update reservation set status='READY',version=version+1,restroom_id=?,ready_at=?,expires_at=? where id=?",
            roomId,
            time(readyAt),
            time(readyAt.plus(config.entryGracePeriod())),
            reservation.id());
    room(roomId, "RESERVED");
    event("RESERVATION_READY", reservation);
    sms.enqueue(reservation.id());
  }

  @Transactional
  public ReservationView create(String user, Types.RestroomPreference preference, int duration) {
    return create(user, preference, duration, null, null);
  }

  @Transactional
  public ReservationView create(
      String user, Types.RestroomPreference preference, int duration, Long floorId, Long exact) {
    store.jdbc().queryForMap("select id from app_user where id=? for update", user);
    var scope = store.access().scope(user);
    var selected = store.access().floor(scope, floorId);
    long floor = selected.id();
    scope.require(Objects.equals(scope.org(), selected.org()));
    store.lock(floor);
    if (scope.team() != null
        && store
            .jdbc()
            .queryForList("select id from enabled_team where id=?", scope.team())
            .isEmpty()) throw new Failure("INVALID_TEAM", 409);
    if (preference == null) {
      if (exact == null) throw new Failure("INVALID_PREFERENCE", 400);
      preference = Types.RestroomPreference.ANY;
    }
    if (duration < config.minimumDurationMinutes() || duration > config.maximumDurationMinutes())
      throw new Failure("INVALID_DURATION", 400);
    if (store.current(user) != null) throw new Failure("ACTIVE_RESERVATION_ALREADY_EXISTS", 409);
    requireEligibleRoom(preference, floor, scope.team(), exact);
    String id = UUID.randomUUID().toString();
    long ticket = store.seq("ticket_seq"), sequence = store.seq("queue_seq");
    store
        .jdbc()
        .update(
            "insert into reservation(id,ticket_number,user_id,preference,status,queue_sequence,estimated_duration_minutes,created_at,organization_id,floor_id,team_id,requested_restroom_id) values(?,?,?,?,'WAITING',?,?,?,?,?,?,?)",
            id,
            "RQ-" + ticket,
            user,
            preference.name(),
            sequence,
            duration,
            time(clock.instant()),
            scope.org(),
            floor,
            scope.team(),
            exact);
    event("RESERVATION_CREATED", store.get(id));
    allocate(floor);
    return store.get(id);
  }

  @Transactional
  public ReservationView start(String user, String id) {
    store.lock(store.own(id, user).floorId());
    var r = store.own(id, user);
    if (!r.status().equals("READY")) throw new Failure("INVALID_RESERVATION_STATE", 409);
    if (!clock.instant().isBefore(r.expiresAt())) throw new Failure("RESERVATION_EXPIRED", 409);
    checkTransition(r, "IN_USE", false);
    Instant now = clock.instant();
    store
        .jdbc()
        .update(
            "update reservation set status='IN_USE',version=version+1,started_at=?,estimated_end_at=? where id=?",
            time(now),
            time(now.plus(Duration.ofMinutes(r.estimatedDurationMinutes()))),
            id);
    room(r.restroomId(), "OCCUPIED");
    event("RESERVATION_STARTED", r);
    return store.get(id);
  }

  @Transactional
  public ReservationView complete(String user, String id) {
    store.lock(store.own(id, user).floorId());
    var r = store.own(id, user);
    finish(r);
    return store.get(id);
  }

  void finish(ReservationView r) {
    transition(r, "COMPLETED", false);
    store
        .jdbc()
        .update(
            "update reservation set completed_at=?,actual_duration_seconds=? where id=?",
            time(clock.instant()),
            Math.max(0, Duration.between(r.startedAt(), clock.instant()).getSeconds()),
            r.id());
    room(r.restroomId(), "AVAILABLE");
    event("RESERVATION_COMPLETED", r);
    allocate(r.floorId());
  }

  @Transactional
  public ReservationView cancel(String user, String id) {
    store.lock(store.own(id, user).floorId());
    var r = store.own(id, user);
    transition(r, "CANCELED", false);
    store
        .jdbc()
        .update("update reservation set canceled_at=? where id=?", time(clock.instant()), id);
    if (r.restroomId() != null) room(r.restroomId(), "AVAILABLE");
    event("RESERVATION_CANCELED", r);
    allocate(r.floorId());
    return store.get(id);
  }

  @Transactional
  public ExtensionResult extend(String user, String id, String key) {
    store.lock(store.own(id, user).floorId());
    var r = store.own(id, user);
    var previous =
        store
            .jdbc()
            .query(
                "select duration_minutes,estimated_end_at from extension_request where reservation_id=? and request_key=?",
                (row, index) ->
                    new ExtensionResult(
                        row.getInt("duration_minutes"),
                        QueueStore.instant(row, "estimated_end_at")),
                id,
                key);
    if (!previous.isEmpty()) return previous.getFirst();
    if (!r.status().equals("IN_USE")) throw new Failure("INVALID_RESERVATION_STATE", 409);
    int total = r.estimatedDurationMinutes() + config.extensionMinutes();
    if (total > config.maximumTotalMinutes()) throw new Failure("EXTENSION_LIMIT_EXCEEDED", 409);
    Instant end = r.estimatedEndAt().plus(Duration.ofMinutes(config.extensionMinutes()));
    store
        .jdbc()
        .update(
            "update reservation set estimated_duration_minutes=?,estimated_end_at=?,overtime_notified=0,reminder_notified=0,version=version+1 where id=?",
            total,
            time(end),
            id);
    store.jdbc().update("insert into extension_request values(?,?,?,?)", id, key, total, time(end));
    event("RESERVATION_EXTENDED", r);
    return new ExtensionResult(total, end);
  }

  @Transactional
  public ReservationView preference(String user, String id, Types.RestroomPreference preference) {
    store.lock(store.own(id, user).floorId());
    var r = store.own(id, user);
    if (!r.status().equals("WAITING")) throw new Failure("INVALID_RESERVATION_STATE", 409);
    requireEligibleRoom(preference, r.floorId(), r.teamId(), r.requestedRestroomId());
    store
        .jdbc()
        .update(
            "update reservation set preference=?,queue_sequence=?,version=version+1 where id=?",
            preference.name(),
            store.seq("queue_seq"),
            id);
    event("RESERVATION_PREFERENCE_CHANGED", r);
    allocate(r.floorId());
    return store.get(id);
  }

  public void tick() {
    for (long floor :
        store
            .jdbc()
            .queryForList(
                "select distinct floor_id from reservation where status in ('WAITING','READY','IN_USE') order by floor_id",
                Long.class)) transactions.executeWithoutResult(status -> tick(floor));
  }

  private void tick(long floor) {
    store.lock(floor);
    for (var r : store.active(floor)) {
      if (r.status().equals("READY") && !clock.instant().isBefore(r.expiresAt())) {
        transition(r, "EXPIRED", false);
        room(r.restroomId(), "AVAILABLE");
        event("RESERVATION_EXPIRED", r);
      } else if (r.status().equals("IN_USE") && !clock.instant().isBefore(r.estimatedEndAt())) {
        if (store
                .jdbc()
                .update(
                    "update reservation set overtime_notified=1 where id=? and overtime_notified=0",
                    r.id())
            == 1) event("RESTROOM_OVERTIME", r);
      } else if (r.status().equals("IN_USE")
          && !clock.instant().isBefore(r.estimatedEndAt().minus(config.reminderBeforeEnd()))) {
        if (store
                .jdbc()
                .update(
                    "update reservation set reminder_notified=1 where id=? and reminder_notified=0",
                    r.id())
            == 1) event("RESERVATION_ENDING_SOON", r);
      }
    }
    allocate(floor);
  }

  @Transactional
  public void maintenance(String actor, long id, Types.RestroomStatus status) {
    var targets =
        store.jdbc().queryForList("select floor_id from restroom where id=?", Long.class, id);
    if (targets.isEmpty()) throw new Failure("RESTROOM_NOT_FOUND", 404);
    long floor = targets.getFirst();
    var scope = store.access().scope(actor);
    scope.require(scope.manages(floor));
    store.lock(floor);
    var rooms = store.jdbc().queryForList("select status,team_id from restroom where id=?", id);
    if (rooms.isEmpty()) throw new Failure("RESTROOM_NOT_FOUND", 404);
    if (status == Types.RestroomStatus.OCCUPIED || status == Types.RestroomStatus.RESERVED)
      throw new Failure("INVALID_RESTROOM_STATUS", 400);
    if (rooms.getFirst().get("STATUS").equals("OCCUPIED"))
      throw new Failure("MAINTENANCE_CONFLICT", 409);
    for (var r : store.active(floor))
      if (Objects.equals(r.restroomId(), id)) {
        transition(r, "WAITING", true);
        store
            .jdbc()
            .update(
                "update reservation set restroom_id=null,ready_at=null,expires_at=null where id=?",
                r.id());
        event("RESERVATION_REALLOCATED", r);
      }
    room(id, status.name());
    audit(actor, "RESTROOM_STATUS_CHANGED", Long.toString(id), status.name());
    events.afterCommit(
        "RESTROOM_STATUS_CHANGED",
        null,
        floor,
        (Long) rooms.getFirst().get("team_id"),
        Map.of("restroomId", id, "status", status));
    allocate(floor);
  }

  @Transactional
  public ReservationView forceComplete(String actor, String id, boolean vacant, String reason) {
    var target = store.get(id);
    store.lock(target.floorId());
    var scope = store.access().scope(actor);
    scope.require(scope.manages(target.floorId()) || scope.managesTeam(target.teamId()));
    if (reason == null || reason.isBlank() || reason.length() > 500)
      throw new Failure("INVALID_REASON", 400);
    if (!vacant) throw new Failure("PHYSICAL_VACANCY_REQUIRED", 400);
    var r = store.get(id);
    if (!r.status().equals("IN_USE")) throw new Failure("INVALID_RESERVATION_STATE", 409);
    finish(r);
    audit(actor, "FORCE_COMPLETE", id, reason);
    return store.get(id);
  }

  void audit(String actor, String action, String id, String reason) {
    store
        .jdbc()
        .update(
            "insert into admin_audit values(?,?,?,?,?,?)",
            UUID.randomUUID().toString(),
            actor,
            action,
            id,
            reason,
            time(clock.instant()));
  }

  private void requireEligibleRoom(
      Types.RestroomPreference preference, long floor, Long team, Long exact) {
    int eligible =
        store
            .jdbc()
            .queryForObject(
                "select count(*) from enabled_restroom where floor_id=? and (team_id is null or team_id=?) and (?::bigint is null or id=?) and status not in ('CLEANING','OUT_OF_SERVICE') and (?='ANY' or restroom_type=?)",
                Integer.class,
                floor,
                team,
                exact,
                exact,
                preference.name(),
                preference.name());
    if (eligible == 0) throw new Failure("RESTROOM_OUT_OF_SERVICE", 409);
  }
}
