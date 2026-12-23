package com.axel.pennywise.domain.paymentmethod;

import com.axel.pennywise.domain.transaction.PaymentMethod;
import com.axel.pennywise.domain.transaction.TransactionRepository;
import com.axel.pennywise.domain.user.UserEntity;
import com.axel.pennywise.domain.user.UserRepository;
import com.axel.pennywise.exception.ApiException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PaymentMethodService {
  static final int MAX_PER_USER = 30;

  private final PaymentMethodRepository repo;
  private final UserRepository userRepo;
  private final TransactionRepository txRepo;

  @Transactional(readOnly = true)
  public List<PaymentMethodEntity> list(UUID userId) {
    return repo.findActiveInOrder(userId);
  }

  @Transactional(readOnly = true)
  public Map<String, PaymentMethodEntity> byImportName(UUID userId) {
    return repo.findActiveInOrder(userId).stream()
        .collect(
            Collectors.toMap(
                p -> importName(p.getName()), Function.identity(), (first, duplicate) -> first));
  }

  public static String importName(String name) {
    return collapseSpaces(name).toLowerCase(Locale.ROOT);
  }

  @Transactional(readOnly = true)
  public PaymentMethodEntity requireOwned(UUID id, UUID userId) {
    return repo.findByIdAndUser_IdAndDeletedAtIsNull(id, userId)
        .orElseThrow(
            () -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Payment method not found"));
  }

  @Transactional
  public PaymentMethodEntity create(UserEntity user, String name, PaymentMethod kind) {
    lockUser(user.getId());
    List<PaymentMethodEntity> active = repo.findActiveInOrder(user.getId());
    if (active.size() >= MAX_PER_USER) {
      throw new ApiException(
          HttpStatus.CONFLICT,
          "PAYMENT_METHOD_LIMIT_REACHED",
          "At most " + MAX_PER_USER + " payment methods are allowed");
    }
    PaymentMethodEntity method = new PaymentMethodEntity();
    method.setUser(user);
    method.setName(usableName(name, active));
    method.setKind(kind);
    method.setSortOrder(
        active.stream().mapToLong(PaymentMethodEntity::getSortOrder).max().orElse(-1) + 1);
    return repo.saveAndFlush(method);
  }

  @Transactional
  public PaymentMethodEntity update(
      UUID userId, UUID id, long expectedVersion, String name, PaymentMethod kind, Long sortOrder) {
    lockUser(userId);
    PaymentMethodEntity method = requireVersion(requireOwned(id, userId), expectedVersion);
    if (name != null) {
      List<PaymentMethodEntity> others =
          repo.findActiveInOrder(userId).stream().filter(p -> !p.getId().equals(id)).toList();
      method.setName(usableName(name, others));
    }
    if (sortOrder != null) method.setSortOrder(sortOrder);
    if (kind != null && kind != method.getKind()) {
      method.setKind(kind);
      txRepo.updateKindOfCustomPaymentMethod(id, kind);
    }
    return repo.saveAndFlush(method);
  }

  @Transactional
  public void delete(UUID userId, UUID id, long expectedVersion) {
    lockUser(userId);
    PaymentMethodEntity method = requireVersion(requireOwned(id, userId), expectedVersion);
    method.setDeletedAt(OffsetDateTime.now(ZoneOffset.UTC));
    repo.saveAndFlush(method);
  }

  private void lockUser(UUID userId) {
    userRepo
        .lockActiveById(userId)
        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "User not found"));
  }

  private static String usableName(String raw, List<PaymentMethodEntity> others) {
    String name = collapseSpaces(raw);
    if (name.isBlank()) {
      throw invalid("Payment method name is required");
    }
    if (PaymentMethod.fromLabel(name).isPresent()) {
      throw invalid("Payment method name is already used by a built-in method");
    }
    if (others.stream().anyMatch(p -> p.getName().equalsIgnoreCase(name))) {
      throw new ApiException(HttpStatus.CONFLICT, "CONFLICT", "Payment method name already exists");
    }
    return name;
  }

  private static PaymentMethodEntity requireVersion(
      PaymentMethodEntity method, long expectedVersion) {
    if (method.getVersion() != expectedVersion) {
      throw new ApiException(
          HttpStatus.PRECONDITION_FAILED,
          "ETAG_MISMATCH",
          "Resource was modified. Re-fetch and retry.");
    }
    return method;
  }

  private static String collapseSpaces(String value) {
    return value.trim().replaceAll("\\s+", " ");
  }

  private static ApiException invalid(String message) {
    return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
  }
}
