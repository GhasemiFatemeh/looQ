package com.restroom.queue.user;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "app_user")
public class User {
  @Id
  @Column(length = 36)
  private String id;

  @Column(length = 64, nullable = false)
  private String username;

  @Column(name = "password_hash", length = 100, nullable = false)
  private String passwordHash;

  @Column(name = "first_name", length = 100, nullable = false)
  private String firstName;

  @Column(name = "last_name", length = 100, nullable = false)
  private String lastName;

  @Column(length = 254)
  private String email;

  @Column(length = 10, nullable = false)
  private String role;

  @Column(nullable = false)
  private int enabled;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  protected User() {}
}
