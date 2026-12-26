package com.restroom.queue.dashboard;

import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** Read endpoints backed by the same consistent dashboard snapshot. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Queue and reservations")
public class DashboardApi {
  private final DashboardService dashboard;

  public DashboardApi(DashboardService dashboard) {
    this.dashboard = dashboard;
  }

  @GetMapping("/dashboard")
  public DashboardService.Dashboard dashboard(
      Authentication user, @RequestParam(required = false) Long floorId) {
    return dashboard.dashboard(user.getName(), floorId);
  }

  @GetMapping("/restrooms")
  public List<DashboardService.RoomView> restrooms(Authentication user) {
    return dashboard.dashboard(user.getName()).restrooms();
  }

  @GetMapping("/restrooms/{id}")
  public DashboardService.RoomView room(Authentication user, @PathVariable long id) {
    return dashboard.room(user.getName(), id);
  }

  @GetMapping("/restrooms/{id}/queue")
  public List<DashboardService.QueueEntry> roomQueue(Authentication user, @PathVariable long id) {
    return dashboard.room(user.getName(), id).queueEntries();
  }
}
