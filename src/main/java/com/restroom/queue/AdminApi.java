package com.restroom.queue;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/users")
public class AdminApi {
  public enum Role {
    USER,
    ADMIN
  }

  public record Create(
      @NotBlank @Size(max = 100) String firstName,
      @NotBlank @Size(max = 100) String lastName,
      @NotBlank @Pattern(regexp = "[A-Za-z0-9_.-]{1,64}") String username,
      @NotBlank @Size(min = 8, max = 72) String password,
      @Email @Size(max = 254) String email,
      @NotNull Role role,
      boolean enabled) {}

  public record Patch(
      Boolean enabled,
      @Size(min = 1, max = 100) String firstName,
      @Size(min = 1, max = 100) String lastName) {}

  private final UserAdminService users;

  public AdminApi(UserAdminService users) {
    this.users = users;
  }

  @GetMapping
  public Object list(
      Authentication a,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size) {
    return users.list(a.getName(), page, size);
  }

  @PostMapping
  @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
  public Object create(Authentication a, @Valid @RequestBody Create r) {
    return users.create(a.getName(), r);
  }

  @PatchMapping("/{id}")
  public Object patch(Authentication a, @PathVariable String id, @Valid @RequestBody Patch r) {
    return users.patch(a.getName(), id, r);
  }

  @PutMapping("/{id}/disable")
  public Object disable(Authentication a, @PathVariable String id) {
    return users.patch(a.getName(), id, new Patch(false, null, null));
  }
}
