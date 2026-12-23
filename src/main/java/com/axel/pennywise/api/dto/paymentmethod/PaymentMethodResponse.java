package com.axel.pennywise.api.dto.paymentmethod;

import com.axel.pennywise.domain.paymentmethod.PaymentMethodEntity;
import com.axel.pennywise.domain.transaction.PaymentMethod;
import java.time.OffsetDateTime;
import java.util.UUID;

public record PaymentMethodResponse(
    UUID id,
    String name,
    PaymentMethod kind,
    long sortOrder,
    OffsetDateTime createdAt,
    OffsetDateTime updatedAt,
    long version) {
  public static PaymentMethodResponse from(PaymentMethodEntity method) {
    return new PaymentMethodResponse(
        method.getId(),
        method.getName(),
        method.getKind(),
        method.getSortOrder(),
        method.getCreatedAt(),
        method.getUpdatedAt(),
        method.getVersion());
  }
}
