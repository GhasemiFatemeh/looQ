package com.restroom.queue.reservation;

import java.util.List;
import java.util.Optional;

/** Deterministic room choice. Callers provide rooms in ascending ID order. */
public final class AllocationPolicy {
  private AllocationPolicy() {}

  public record AvailableRoom(long id, String type) {}

  public static Optional<AvailableRoom> choose(
      String preference, List<AvailableRoom> available, List<String> followingPreferences) {
    if (!"ANY".equals(preference)) {
      return available.stream().filter(room -> room.type().equals(preference)).findFirst();
    }
    if (available.isEmpty()) {
      return Optional.empty();
    }
    AvailableRoom first = available.getFirst();
    if (available.size() == 2 && preserveForNextSpecific(first.type(), followingPreferences)) {
      return Optional.of(available.get(1));
    }
    return Optional.of(first);
  }

  public static boolean preserveForNextSpecific(String roomType, List<String> preferences) {
    return preferences.stream()
        .filter(preference -> !"ANY".equals(preference))
        .findFirst()
        .map(roomType::equals)
        .orElse(false);
  }
}
