package com.restroom.queue.dashboard;

import com.restroom.queue.Failure;
import com.restroom.queue.reservation.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DashboardService {
  private final QueueStore store;
  private final Clock clock;
  private final QueueProperties config;

  public DashboardService(QueueStore s, Clock c, QueueProperties p) {
    store = s;
    clock = c;
    config = p;
  }

  public record QueueEntry(
      String ticketNumber,
      String firstName,
      String restroomPreference,
      int queuePosition,
      Long estimatedWaitingSeconds,
      boolean waitingTimeUncertain) {}

  public record PublicEntry(
      String ticketNumber,
      String firstName,
      String restroomPreference,
      int queuePosition,
      Long estimatedWaitingSeconds,
      boolean waitingTimeUncertain,
      String avatarSvg) {}

  public record RoomView(
      long organizationId,
      long floorId,
      Long teamId,
      int locationNumber,
      String locationDescription,
      boolean accessible,
      boolean enabled,
      long restroomId,
      String name,
      String restroomType,
      String restroomStatus,
      String occupantFirstName,
      Instant estimatedEndAt,
      long remainingSeconds,
      boolean overtime,
      long overtimeSeconds,
      long waitingCount,
      Long estimatedWaitingSeconds,
      boolean waitingTimeUncertain,
      List<QueueEntry> queueEntries) {}

  public record Dashboard(
      long floorId,
      String floorName,
      int floorNumber,
      Instant serverTime,
      List<RoomView> restrooms,
      List<PublicEntry> queueEntries,
      ReservationView activeReservation,
      Map<String, Long> estimatedWaitingSeconds,
      boolean waitingTimeUncertain) {}

  record Slot(long id, String type, Long seconds, Long team) {
    boolean accepts(ReservationView r) {
      return (team == null || team.equals(r.teamId()))
          && (r.requestedRestroomId() == null || r.requestedRestroomId() == id);
    }
  }

  @Transactional
  public Dashboard dashboard(String user) {
    return dashboard(user, null);
  }

  @Transactional
  public Dashboard dashboard(String user, Long floorId) {
    var scope = store.access().scope(user);
    var f = store.access().floor(scope, floorId);
    store.lock(f.id());
    Map<String, String> avatars = new HashMap<>();
    Instant now = clock.instant();
    var rooms =
        store
            .jdbc()
            .queryForList(
                "select * from restroom where floor_id=? and enabled and (team_id is null or team_id=?) order by id",
                f.id(),
                scope.team());
    var visibleRooms =
        rooms.stream().map(room -> room.get("id")).collect(java.util.stream.Collectors.toSet());
    var active =
        store.active(f.id()).stream()
            .filter(
                r ->
                    (r.requestedRestroomId() == null
                            || visibleRooms.contains(r.requestedRestroomId()))
                        && (r.restroomId() == null || visibleRooms.contains(r.restroomId())))
            .toList();
    Map<String, String> firstNames = new HashMap<>();
    store
        .jdbc()
        .query(
            """
 select u.id,u.first_name,case when u.avatar_public and r.status='WAITING' and nullif(trim(u.first_name),'') is not null then u.avatar_svg end avatar
 from app_user u join reservation r on r.user_id=u.id where r.floor_id=? and r.status in ('WAITING','IN_USE')
 """,
            (org.springframework.jdbc.core.RowCallbackHandler)
                row -> {
                  firstNames.put(row.getString(1), row.getString(2));
                  avatars.put(row.getString(1), row.getString(3));
                },
            f.id());
    var waiting = active.stream().filter(r -> r.status().equals("WAITING")).toList();

    List<Slot> slots = slots(rooms, active, now);
    var estimates = simulate(slots, waiting, config.entryGracePeriod().getSeconds());
    List<QueueEntry> entries = new ArrayList<>();
    List<PublicEntry> top = new ArrayList<>();
    Map<String, ReservationView> tickets = new HashMap<>();
    int position = 0;
    for (var r : waiting) {
      Long eta = estimates.get(r.id());
      tickets.put(r.ticketNumber(), r);
      top.add(
          new PublicEntry(
              r.ticketNumber(),
              firstNames.get(r.userId()),
              r.restroomPreference(),
              position + 1,
              eta,
              eta == null,
              avatars.get(r.userId())));
      entries.add(
          new QueueEntry(
              r.ticketNumber(),
              firstNames.get(r.userId()),
              r.restroomPreference(),
              ++position,
              eta,
              eta == null));
    }
    Map<String, Long> hypothetical = new LinkedHashMap<>();
    for (String p : List.of("IRANIAN", "WESTERN", "ANY")) {
      Long eta = minimum(slots, p);
      hypothetical.put(p, eta);
    }
    List<RoomView> views = new ArrayList<>();
    for (var room : rooms) {
      long id = ((Number) room.get("ID")).longValue();
      String type = (String) room.get("RESTROOM_TYPE"), status = (String) room.get("STATUS");
      var current =
          active.stream().filter(r -> Objects.equals(r.restroomId(), id)).findFirst().orElse(null);
      Instant end = current == null ? null : current.estimatedEndAt();
      boolean overtime = end != null && !now.isBefore(end) && status.equals("OCCUPIED");
      long remaining = end == null ? 0 : Math.max(0, Duration.between(now, end).getSeconds());
      Slot selected = slots.stream().filter(slot -> slot.id() == id).findFirst().orElseThrow();
      var queue =
          entries.stream()
              .filter(e -> selected.accepts(tickets.get(e.ticketNumber())))
              .filter(
                  e -> e.restroomPreference().equals(type) || e.restroomPreference().equals("ANY"))
              .toList();
      Long eta = selected.seconds();
      String occupantFirstName =
          status.equals("OCCUPIED") && current != null && current.status().equals("IN_USE")
              ? firstNames.get(current.userId())
              : null;
      views.add(
          new RoomView(
              f.org(),
              f.id(),
              (Long) room.get("team_id"),
              (Integer) room.get("location_number"),
              (String) room.get("location_description"),
              (Boolean) room.get("accessible"),
              true,
              id,
              (String) room.get("NAME"),
              type,
              status,
              occupantFirstName,
              end,
              remaining,
              overtime,
              overtime ? Duration.between(end, now).getSeconds() : 0,
              queue.size(),
              eta,
              eta == null,
              queue));
    }
    return new Dashboard(
        f.id(),
        f.name(),
        f.number(),
        now,
        views,
        top,
        store.current(user),
        hypothetical,
        entries.stream().anyMatch(QueueEntry::waitingTimeUncertain)
            || views.stream().anyMatch(RoomView::waitingTimeUncertain));
  }

  private List<Slot> slots(
      List<Map<String, Object>> rooms, List<ReservationView> active, Instant now) {
    List<Slot> slots = new ArrayList<>();
    for (var room : rooms) {
      long id = ((Number) room.get("ID")).longValue();
      String status = (String) room.get("STATUS");
      var current =
          active.stream().filter(r -> Objects.equals(r.restroomId(), id)).findFirst().orElse(null);
      Long seconds = 0L;
      if (status.equals("CLEANING") || status.equals("OUT_OF_SERVICE")) seconds = null;
      else if (current != null && current.status().equals("IN_USE"))
        seconds =
            now.isBefore(current.estimatedEndAt())
                ? Duration.between(now, current.estimatedEndAt()).getSeconds()
                : null;
      else if (current != null && current.status().equals("READY"))
        seconds =
            Math.max(0, Duration.between(now, current.expiresAt()).getSeconds())
                + current.estimatedDurationMinutes() * 60L;
      slots.add(
          new Slot(id, (String) room.get("RESTROOM_TYPE"), seconds, (Long) room.get("team_id")));
    }

    return slots;
  }

  // Compute all floors against the same snapshot without loading profiles or taking write locks.
  public Map<Long, Long> estimates(long org, List<Map<String, Object>> rooms) {
    var active =
        store
            .jdbc()
            .query(
                "select * from reservation where organization_id=? and status in ('WAITING','IN_USE','READY') order by queue_sequence",
                QueueStore.MAPPER,
                org)
            .stream()
            .collect(java.util.stream.Collectors.groupingBy(ReservationView::floorId));
    var byFloor =
        rooms.stream()
            .collect(java.util.stream.Collectors.groupingBy(r -> (Long) r.get("floor_id")));
    Map<Long, Long> result = new HashMap<>();
    Instant now = clock.instant();
    byFloor.forEach(
        (id, group) -> {
          var reservations = active.getOrDefault(id, List.of());
          var slots = slots(group, reservations, now);
          simulate(
              slots,
              reservations.stream().filter(r -> r.status().equals("WAITING")).toList(),
              config.entryGracePeriod().getSeconds());
          slots.forEach(slot -> result.put(slot.id(), slot.seconds()));
        });
    return result;
  }

  static Long minimum(List<Slot> slots, String p) {
    return slots.stream()
        .filter(s -> p.equals("ANY") || p.equals(s.type()))
        .map(Slot::seconds)
        .filter(Objects::nonNull)
        .min(Long::compare)
        .orElse(null);
  }

  static Map<String, Long> simulate(
      List<Slot> slots, List<ReservationView> waiting, long entryDelay) {
    Map<String, Long> result = new LinkedHashMap<>();
    for (int i = 0; i < waiting.size(); i++) {
      var r = waiting.get(i);
      Slot chosen = null;
      for (var s : slots)
        if ((r.restroomPreference().equals("ANY") || s.type().equals(r.restroomPreference()))
            && s.accepts(r)
            && s.seconds() != null
            && (chosen == null || s.seconds() < chosen.seconds())) chosen = s;
      if (chosen != null && r.restroomPreference().equals("ANY")) {
        var following =
            waiting.subList(i + 1, waiting.size()).stream()
                .map(ReservationView::restroomPreference)
                .toList();
        if (AllocationPolicy.preserveForNextSpecific(chosen.type(), following)) {
          for (var alternate : slots) {
            if (alternate.accepts(r)
                && !alternate.type().equals(chosen.type())
                && Objects.equals(alternate.seconds(), chosen.seconds())) {
              chosen = alternate;
              break;
            }
          }
        }
      }
      if (chosen == null) {
        result.put(r.id(), null);
        continue;
      }
      result.put(r.id(), chosen.seconds());
      int index = slots.indexOf(chosen);
      slots.set(
          index,
          new Slot(
              chosen.id(),
              chosen.type(),
              chosen.seconds() + r.estimatedDurationMinutes() * 60L + entryDelay,
              chosen.team()));
    }
    return result;
  }

  @Transactional
  public RoomView room(String user, long id) {
    var floors =
        store.jdbc().queryForList("select floor_id from restroom where id=?", Long.class, id);
    if (floors.isEmpty()) throw new Failure("RESTROOM_NOT_FOUND", 404);
    return dashboard(user, floors.getFirst()).restrooms().stream()
        .filter(r -> r.restroomId() == id)
        .findFirst()
        .orElseThrow(() -> new Failure("RESTROOM_NOT_FOUND", 404));
  }
}
