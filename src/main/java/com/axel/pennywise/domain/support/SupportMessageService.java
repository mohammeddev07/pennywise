package com.axel.pennywise.domain.support;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class SupportMessageService {
  private final JdbcTemplate jdbc;

  public void store(UUID userId, String idempotencyKey, String subject, String message) {
    jdbc.update(
        "insert into expense_tracker.support_messages (user_id, idem_key, subject, message)"
            + " values (?, ?, ?, ?) on conflict (user_id, idem_key) do nothing",
        userId,
        idempotencyKey,
        subject.trim(),
        message.trim());
  }
}
