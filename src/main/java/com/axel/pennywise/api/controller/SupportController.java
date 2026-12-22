package com.axel.pennywise.api.controller;

import com.axel.pennywise.api.dto.support.SupportMessageRequest;
import com.axel.pennywise.domain.support.SupportMessageService;
import com.axel.pennywise.domain.user.UserEntity;
import com.axel.pennywise.domain.user.UserService;
import com.axel.pennywise.security.CurrentUser;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/support")
@RequiredArgsConstructor
public class SupportController {
  private static final String LOCAL = "local";

  private final UserService userService;
  private final SupportMessageService supportMessages;

  @PostMapping("/contact")
  public ResponseEntity<Void> contact(
      Authentication auth,
      @RequestHeader("Idempotency-Key") String idempotencyKey,
      @Valid @RequestBody SupportMessageRequest req) {
    UserEntity user =
        userService.getOrCreate(
            auth, CurrentUser.subject().orElse(LOCAL), CurrentUser.email().orElse(null));
    supportMessages.store(user.getId(), idempotencyKey, req.subject(), req.message());
    return ResponseEntity.noContent().build();
  }
}
