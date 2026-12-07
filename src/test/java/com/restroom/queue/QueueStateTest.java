package com.restroom.queue;

import static com.restroom.queue.reservation.Types.ReservationStatus.*;
import static org.junit.jupiter.api.Assertions.*;

import com.restroom.queue.reservation.Types;
import org.junit.jupiter.api.*;

class QueueStateTest {
  @Test
  void allTransitions() {
    for (var from : Types.ReservationStatus.values())
      for (var to : Types.ReservationStatus.values()) {
        boolean expected =
            (from == WAITING && (to == READY || to == CANCELED))
                || (from == READY && (to == IN_USE || to == CANCELED || to == EXPIRED))
                || (from == IN_USE && to == COMPLETED);
        assertEquals(expected, Types.allowed(from, to, false), from + " -> " + to);
      }
  }

  @Test
  void maintenanceIsControlled() {
    assertFalse(Types.allowed(READY, WAITING, false));
    assertTrue(Types.allowed(READY, WAITING, true));
  }
}
