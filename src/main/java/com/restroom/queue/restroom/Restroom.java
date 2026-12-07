package com.restroom.queue.restroom;

import com.restroom.queue.reservation.Types.*;
import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "restroom")
public class Restroom {
  @Id private Long id;

  @Column(nullable = false, length = 100)
  private String name;

  @Enumerated(EnumType.STRING)
  @Column(name = "restroom_type", nullable = false, length = 10)
  private RestroomType type;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private RestroomStatus status;

  @Version private long version;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  protected Restroom() {}
}
