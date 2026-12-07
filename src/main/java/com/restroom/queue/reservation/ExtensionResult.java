package com.restroom.queue.reservation;

import java.time.Instant;

/** Stable response for both the initial extension and its idempotent replay. */
public record ExtensionResult(int estimatedDurationMinutes, Instant estimatedEndAt) {}
