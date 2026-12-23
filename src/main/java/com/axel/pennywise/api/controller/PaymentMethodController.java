package com.axel.pennywise.api.controller;

import com.axel.pennywise.api.dto.common.ItemsResponse;
import com.axel.pennywise.api.dto.paymentmethod.PaymentMethodCreateRequest;
import com.axel.pennywise.api.dto.paymentmethod.PaymentMethodResponse;
import com.axel.pennywise.api.dto.paymentmethod.PaymentMethodUpdateRequest;
import com.axel.pennywise.domain.paymentmethod.PaymentMethodEntity;
import com.axel.pennywise.domain.paymentmethod.PaymentMethodService;
import com.axel.pennywise.domain.user.UserEntity;
import com.axel.pennywise.domain.user.UserService;
import com.axel.pennywise.exception.ApiException;
import com.axel.pennywise.security.CurrentUser;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/payment-methods")
@RequiredArgsConstructor
public class PaymentMethodController {
  private final UserService userService;
  private final PaymentMethodService service;

  @GetMapping
  public ItemsResponse<PaymentMethodResponse> list(Authentication auth) {
    return new ItemsResponse<>(
        service.list(user(auth).getId()).stream().map(PaymentMethodResponse::from).toList());
  }

  @PostMapping
  public ResponseEntity<PaymentMethodResponse> create(
      Authentication auth, @Valid @RequestBody PaymentMethodCreateRequest req) {
    return respond(HttpStatus.CREATED, service.create(user(auth), req.name(), req.kind()));
  }

  @PatchMapping("/{paymentMethodId}")
  public ResponseEntity<PaymentMethodResponse> patch(
      Authentication auth,
      @PathVariable UUID paymentMethodId,
      @RequestHeader("If-Match") String ifMatch,
      @Valid @RequestBody PaymentMethodUpdateRequest req) {
    if (req.name() == null && req.kind() == null && req.sortOrder() == null) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_ERROR",
          "PATCH request must contain at least one field");
    }
    return respond(
        HttpStatus.OK,
        service.update(
            user(auth).getId(),
            paymentMethodId,
            version(ifMatch),
            req.name(),
            req.kind(),
            req.sortOrder()));
  }

  @DeleteMapping("/{paymentMethodId}")
  public ResponseEntity<Void> delete(
      Authentication auth,
      @PathVariable UUID paymentMethodId,
      @RequestHeader("If-Match") String ifMatch) {
    service.delete(user(auth).getId(), paymentMethodId, version(ifMatch));
    return ResponseEntity.noContent().build();
  }

  private UserEntity user(Authentication auth) {
    return userService.getOrCreate(
        auth, CurrentUser.subject().orElse("local"), CurrentUser.email().orElse(null));
  }

  private static ResponseEntity<PaymentMethodResponse> respond(
      HttpStatus status, PaymentMethodEntity method) {
    return ResponseEntity.status(status)
        .eTag("\"" + method.getVersion() + "\"")
        .body(PaymentMethodResponse.from(method));
  }

  private static long version(String ifMatch) {
    try {
      return Long.parseLong(ifMatch.trim().replaceAll("^\"|\"$", ""));
    } catch (NumberFormatException e) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IF_MATCH", "Invalid If-Match value");
    }
  }
}
