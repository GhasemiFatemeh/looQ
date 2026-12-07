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

  public record RoomView(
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
      Instant serverTime,
      List<RoomView> restrooms,
      List<QueueEntry> queueEntries,
      ReservationView activeReservation,
      Map<String, Long> estimatedWaitingSeconds,
      boolean waitingTimeUncertain) {}

  record Slot(long id, String type, Long seconds) {}

  @Transactional
  public Dashboard dashboard(String user) {
    // One statement snapshot per table; writers serialize with both room locks. Read dashboard
    // under the same lock for consistency.
    store.lock();
    Instant now = clock.instant();
    var active = store.active();
    Map<String, String> firstNames = new HashMap<>();
    store
        .jdbc()
        .query(
            "select u.id,u.first_name from app_user u where exists "
                + "(select 1 from reservation r where r.user_id=u.id and r.status in ('WAITING','READY','IN_USE'))",
            (org.springframework.jdbc.core.RowCallbackHandler)
                row -> firstNames.put(row.getString("id"), row.getString("first_name")));
    var waiting = active.stream().filter(r -> r.status().equals("WAITING")).toList();
    var rooms =
        store.jdbc().queryForList("select id,name,restroom_type,status from restroom order by id");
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
      slots.add(new Slot(id, (String) room.get("RESTROOM_TYPE"), seconds));
    }
    var estimates = simulate(slots, waiting, config.entryGracePeriod().getSeconds());
    List<QueueEntry> entries = new ArrayList<>();
    int position = 0;
    for (var r : waiting) {
      Long eta = estimates.get(r.id());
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
      var queue =
          entries.stream()
              .filter(
                  e -> e.restroomPreference().equals(type) || e.restroomPreference().equals("ANY"))
              .toList();
      Long eta = hypothetical.get(type);
      String occupantFirstName =
          status.equals("OCCUPIED") && current != null && current.status().equals("IN_USE")
              ? firstNames.get(current.userId())
              : null;
      views.add(
          new RoomView(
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
        now,
        views,
        entries,
        active.stream().filter(r -> r.userId().equals(user)).findFirst().orElse(null),
        hypothetical,
        entries.stream().anyMatch(QueueEntry::waitingTimeUncertain)
            || views.stream().anyMatch(RoomView::waitingTimeUncertain));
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
            && s.seconds() != null
            && (chosen == null || s.seconds() < chosen.seconds())) chosen = s;
      if (chosen != null && r.restroomPreference().equals("ANY")) {
        var following =
            waiting.subList(i + 1, waiting.size()).stream()
                .map(ReservationView::restroomPreference)
                .toList();
        if (AllocationPolicy.preserveForNextSpecific(chosen.type(), following)) {
          for (var alternate : slots) {
            if (!alternate.type().equals(chosen.type())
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
              chosen.seconds() + r.estimatedDurationMinutes() * 60L + entryDelay));
    }
    return result;
  }

  @Transactional
  public RoomView room(String user, long id) {
    return dashboard(user).restrooms().stream()
        .filter(r -> r.restroomId() == id)
        .findFirst()
        .orElseThrow(() -> new Failure("RESTROOM_NOT_FOUND", 404));
  }
}
