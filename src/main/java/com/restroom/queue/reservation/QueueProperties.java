package com.restroom.queue.reservation;

import java.time.*;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.queue")
public record QueueProperties(
    int minimumDurationMinutes,
    int maximumDurationMinutes,
    int extensionMinutes,
    int maximumTotalMinutes,
    Duration entryGracePeriod,
    Duration reminderBeforeEnd) {}
