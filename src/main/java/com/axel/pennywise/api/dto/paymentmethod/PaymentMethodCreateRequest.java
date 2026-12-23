package com.axel.pennywise.api.dto.paymentmethod;

import com.axel.pennywise.domain.transaction.PaymentMethod;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record PaymentMethodCreateRequest(
    @NotBlank @Size(max = 40) String name, @NotNull PaymentMethod kind) {}
