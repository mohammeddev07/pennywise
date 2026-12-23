package com.axel.pennywise.api.dto.paymentmethod;

import com.axel.pennywise.domain.transaction.PaymentMethod;
import jakarta.validation.constraints.Size;

public record PaymentMethodUpdateRequest(
    @Size(max = 40) String name, PaymentMethod kind, Long sortOrder) {}
