package com.restroom.queue.reservation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class AllocationPolicyTest {
  private final AllocationPolicy.AvailableRoom iranian =
      new AllocationPolicy.AvailableRoom(1, "IRANIAN");
  private final AllocationPolicy.AvailableRoom western =
      new AllocationPolicy.AvailableRoom(2, "WESTERN");

  @Test
  void anyPreservesRoomNeededByNextSpecificTicket() {
    assertEquals(
        western,
        AllocationPolicy.choose("ANY", List.of(iranian, western), List.of("ANY", "IRANIAN"))
            .orElseThrow());
  }

  @Test
  void specificTicketCannotUseWrongRoom() {
    assertTrue(AllocationPolicy.choose("WESTERN", List.of(iranian), List.of()).isEmpty());
  }

  @Test
  void anyUsesDeterministicFirstRoomWithoutSpecificDemand() {
    assertEquals(
        iranian,
        AllocationPolicy.choose("ANY", List.of(iranian, western), List.of("ANY")).orElseThrow());
  }

  @Test
  void singleAvailableRoomIsNotBlockedByLaterDemand() {
    assertEquals(
        iranian,
        AllocationPolicy.choose("ANY", List.of(iranian), List.of("IRANIAN")).orElseThrow());
  }
}
