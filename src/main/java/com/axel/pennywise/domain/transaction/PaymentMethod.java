package com.axel.pennywise.domain.transaction;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

public enum PaymentMethod {
  CASH,
  CARD,
  BANK_TRANSFER,
  WALLET,
  OTHER;

  public static Optional<PaymentMethod> fromLabel(String label) {
    String normalized = label.trim().toUpperCase(Locale.ROOT).replaceAll("[\\s-]+", "_");
    return Arrays.stream(values()).filter(m -> m.name().equals(normalized)).findFirst();
  }
}
