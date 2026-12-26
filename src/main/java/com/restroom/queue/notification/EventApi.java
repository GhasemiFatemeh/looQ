package com.restroom.queue.notification;

import com.restroom.queue.dashboard.DashboardService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1/events")
@Tag(name = "Queue and reservations")
public class EventApi {
  private final EventHub events;
  private final DashboardService dashboard;

  public EventApi(EventHub events, DashboardService dashboard) {
    this.events = events;
    this.dashboard = dashboard;
  }

  @Operation(summary = "Authenticated SSE; fetch the dashboard after reconnect or resyncRequired")
  @GetMapping(produces = "text/event-stream")
  public SseEmitter events(
      JwtAuthenticationToken user, @RequestParam(required = false) Long floorId) {
    return events.subscribe(
        user.getName(),
        user.getToken().getExpiresAt(),
        ((Number) user.getToken().getClaim("ver")).longValue(),
        dashboard.dashboard(user.getName(), floorId),
        floorId == null);
  }
}
