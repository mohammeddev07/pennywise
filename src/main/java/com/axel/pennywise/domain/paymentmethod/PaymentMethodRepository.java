package com.axel.pennywise.domain.paymentmethod;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentMethodRepository extends JpaRepository<PaymentMethodEntity, UUID> {
  @Query(
      """
      select p
      from PaymentMethodEntity p
      where p.user.id = :userId
        and p.deletedAt is null
      order by p.sortOrder, p.createdAt, p.id
      """)
  List<PaymentMethodEntity> findActiveInOrder(@Param("userId") UUID userId);

  Optional<PaymentMethodEntity> findByIdAndUser_IdAndDeletedAtIsNull(UUID id, UUID userId);
}
