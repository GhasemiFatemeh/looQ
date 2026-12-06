package com.restroom.queue.reservation;

import com.restroom.queue.dashboard.DashboardService;
import com.restroom.queue.notification.EventHub;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.validation.annotation.Validated;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/v1")
@Validated
@Tag(name = "Queue and reservations", description = "FIFO restroom allocation, explicit entry/exit, dashboard and real-time notifications")
public class QueueApi {
    private final QueueService queue;
    private final QueueStore store;
    private final DashboardService dashboard;
    private final EventHub events;

    public QueueApi(QueueService q, QueueStore s, DashboardService d, EventHub e) {
        queue = q;
        store = s;
        dashboard = d;
        events = e;
    }

    public record Create(
            @NotNull @io.swagger.v3.oas.annotations.media.Schema(example = "ANY") Types.RestroomPreference restroomPreference,
            @Min(1) @io.swagger.v3.oas.annotations.media.Schema(example = "5") int estimatedDurationMinutes) {
    }

    public record Preference(@NotNull Types.RestroomPreference restroomPreference) {
    }

    public record Maintenance(@NotNull Types.RestroomStatus status) {
    }

    public record Override(@AssertTrue boolean physicalVacancyConfirmed, @NotBlank @Size(max = 500) String reason) {
    }

    @Operation(summary = "Reserve a restroom or join the FIFO queue")
    @PostMapping("/reservations")
    @ResponseStatus(HttpStatus.CREATED)
    public ReservationView create(Authentication a, @Valid @RequestBody Create r) {
        return queue.create(a.getName(), r.restroomPreference(), r.estimatedDurationMinutes());
    }

    @GetMapping("/reservations/me/active")
    public ReservationView active(Authentication a) {
        return dashboard.dashboard(a.getName()).activeReservation();
    }

    @GetMapping("/reservations/{id}")
    public ReservationView get(Authentication a, @PathVariable String id) {
        return store.own(id, a.getName());
    }

    @Operation(summary = "Confirm physical entry before the READY deadline")
    @PostMapping("/reservations/{id}/start")
    public ReservationView start(Authentication a, @PathVariable String id) {
        return queue.start(a.getName(), id);
    }

    @Operation(summary = "Confirm exit and atomically promote the next eligible ticket")
    @PostMapping("/reservations/{id}/complete")
    public ReservationView complete(Authentication a, @PathVariable String id) {
        return queue.complete(a.getName(), id);
    }

    @PostMapping("/reservations/{id}/cancel")
    public ReservationView cancel(Authentication a, @PathVariable String id) {
        return queue.cancel(a.getName(), id);
    }

    @Operation(summary = "Extend estimated duration once per Idempotency-Key")
    @PostMapping("/reservations/{id}/extend")
    public Object extend(Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 128) String key) {
        return queue.extend(a.getName(), id, key);
    }

    @PatchMapping("/reservations/{id}/preference")
    public ReservationView preference(Authentication a, @PathVariable String id, @Valid @RequestBody Preference r) {
        return queue.preference(a.getName(), id, r.restroomPreference());
    }

    @GetMapping("/dashboard")
    public DashboardService.Dashboard dashboard(Authentication a) {
        return dashboard.dashboard(a.getName());
    }

    @GetMapping("/restrooms")
    public java.util.List<DashboardService.RoomView> restrooms(Authentication a) {
        return dashboard.dashboard(a.getName()).restrooms();
    }

    @GetMapping("/restrooms/{id}")
    public DashboardService.RoomView room(Authentication a, @PathVariable long id) {
        return dashboard.room(a.getName(), id);
    }

    @GetMapping("/restrooms/{id}/queue")
    public java.util.List<DashboardService.QueueEntry> roomQueue(Authentication a, @PathVariable long id) {
        return dashboard.room(a.getName(), id).queueEntries();
    }

    @Operation(summary = "Authenticated SSE; fetch the dashboard after reconnect or resyncRequired")
    @GetMapping(value = "/events", produces = "text/event-stream")
    public SseEmitter events(JwtAuthenticationToken a) {
        return events.subscribe(a.getName(), a.getToken().getExpiresAt(), ((Number) a.getToken().getClaim("ver")).longValue(), dashboard.dashboard(a.getName()));
    }

    @PatchMapping("/admin/restrooms/{id}/status")
    public void maintenance(Authentication a, @PathVariable long id, @Valid @RequestBody Maintenance r) {
        queue.maintenance(a.getName(), id, r.status());
    }

    @PostMapping("/admin/reservations/{id}/force-complete")
    public ReservationView force(Authentication a, @PathVariable String id, @Valid @RequestBody Override r) {
        return queue.forceComplete(a.getName(), id, r.physicalVacancyConfirmed(), r.reason());
    }
}


