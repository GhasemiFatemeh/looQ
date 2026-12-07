package com.restroom.queue.reservation;

public final class Types {
  private Types() {}

  public enum RestroomType {
    IRANIAN,
    WESTERN
  }

  public enum RestroomPreference {
    IRANIAN,
    WESTERN,
    ANY
  }

  public enum RestroomStatus {
    AVAILABLE,
    RESERVED,
    OCCUPIED,
    CLEANING,
    OUT_OF_SERVICE
  }

  public enum ReservationStatus {
    WAITING,
    READY,
    IN_USE,
    COMPLETED,
    CANCELED,
    EXPIRED
  }

  public static boolean allowed(ReservationStatus from, ReservationStatus to, boolean maintenance) {
    return switch (from) {
      case WAITING -> to == ReservationStatus.READY || to == ReservationStatus.CANCELED;
      case READY ->
          to == ReservationStatus.IN_USE
              || to == ReservationStatus.CANCELED
              || to == ReservationStatus.EXPIRED
              || (maintenance && to == ReservationStatus.WAITING);
      case IN_USE -> to == ReservationStatus.COMPLETED;
      default -> false;
    };
  }
}
