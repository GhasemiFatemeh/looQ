package com.restroom.queue.reservation;

import java.time.Instant;

public record ReservationView(
    String id,
    String ticketNumber,
    String userId,
    Long restroomId,
    String restroomPreference,
    String status,
    long queueSequence,
    int estimatedDurationMinutes,
    Instant createdAt,
    Instant readyAt,
    Instant expiresAt,
    Instant startedAt,
    Instant estimatedEndAt,
    Instant completedAt,
    Instant canceledAt,
    Long actualDurationSeconds,
    long version,
    long organizationId,
    long floorId,
    Long requestedRestroomId,
    Long teamId) {}
