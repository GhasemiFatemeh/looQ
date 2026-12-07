package com.restroom.queue.reservation;

import com.restroom.queue.reservation.Types.*;
import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "reservation")
public class Reservation {
  @Id
  @Column(length = 36)
  private String id;

  @Column(name = "ticket_number", length = 40, nullable = false)
  private String ticketNumber;

  @Column(name = "user_id", length = 36, nullable = false)
  private String userId;

  @Column(name = "restroom_id")
  private Long restroomId;

  @Enumerated(EnumType.STRING)
  @Column(length = 10, nullable = false)
  private RestroomPreference preference;

  @Enumerated(EnumType.STRING)
  @Column(length = 20, nullable = false)
  private ReservationStatus status;

  @Column(name = "queue_sequence", nullable = false)
  private long queueSequence;

  @Column(name = "estimated_duration_minutes", nullable = false)
  private int estimatedDurationMinutes;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "ready_at")
  private Instant readyAt;

  @Column(name = "expires_at")
  private Instant expiresAt;

  @Column(name = "started_at")
  private Instant startedAt;

  @Column(name = "estimated_end_at")
  private Instant estimatedEndAt;

  @Column(name = "completed_at")
  private Instant completedAt;

  @Column(name = "canceled_at")
  private Instant canceledAt;

  @Column(name = "actual_duration_seconds")
  private Long actualDurationSeconds;

  @Version private long version;

  protected Reservation() {}
}
