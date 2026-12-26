package com.restroom.queue;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthApi {
  private final AuthService service;

  public AuthApi(AuthService service) {
    this.service = service;
  }

  public record Register(
      @NotBlank @Size(max = 100) String firstName,
      @NotBlank @Size(max = 100) String lastName,
      @NotBlank @Pattern(regexp = "[A-Za-z0-9_.-]{1,64}") String username,
      @NotBlank @Size(min = 8, max = 72) String password,
      @NotBlank String confirmPassword,
      @Email @Size(max = 254) String email,
      @Pattern(regexp = "09[0-9]{9}") String mobileNumber,
      Long organizationId,
      Long teamId,
      String organizationCode) {
    public Register {
      if ("".equals(mobileNumber)) mobileNumber = null;
    }

    public Register(
        String firstName,
        String lastName,
        String username,
        String password,
        String confirmPassword,
        String email,
        String mobile) {
      this(
          firstName,
          lastName,
          username,
          password,
          confirmPassword,
          email,
          mobile,
          null,
          null,
          null);
    }

    public Register(
        String firstName,
        String lastName,
        String username,
        String password,
        String confirmPassword,
        String email) {
      this(firstName, lastName, username, password, confirmPassword, email, null);
    }
  }

  public record Login(@NotBlank String username, @NotBlank String password) {}

  public record Refresh(@NotBlank String refreshToken) {}

  public record Change(
      @NotBlank String currentPassword,
      @NotBlank @Size(min = 8, max = 72) String password,
      @NotBlank String confirmPassword) {}

  @PostMapping("/register")
  @ResponseStatus(HttpStatus.CREATED)
  public Object register(@Valid @RequestBody Register r) {
    return service.register(r);
  }

  @PostMapping("/login")
  public Object login(@Valid @RequestBody Login r) {
    return service.login(r);
  }

  @PostMapping("/refresh")
  public Object refresh(@Valid @RequestBody Refresh r) {
    return service.refresh(r.refreshToken());
  }

  @PostMapping("/logout")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void logout(Authentication a) {
    service.revoke(a.getName());
  }

  @GetMapping("/me")
  public Object me(Authentication a) {
    return service.me(a.getName());
  }

  @PutMapping("/change-password")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void change(Authentication a, @Valid @RequestBody Change r) {
    service.change(a.getName(), r);
  }
}
