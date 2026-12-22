package com.axel.pennywise.domain.idempotency;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface IdempotencyKeyRepository
    extends JpaRepository<IdempotencyKeyEntity, IdempotencyKeyId> {

  @Query(
      value = "select cast(pg_advisory_xact_lock(hashtextextended(:key, 0)) as text)",
      nativeQuery = true)
  String lockUntilTransactionEnds(@Param("key") String key);
}
