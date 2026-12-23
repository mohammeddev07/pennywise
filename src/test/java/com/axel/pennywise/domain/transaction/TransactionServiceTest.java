package com.axel.pennywise.domain.transaction;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.axel.pennywise.api.dto.common.CursorPage;
import com.axel.pennywise.api.dto.transaction.TransactionListFilter;
import com.axel.pennywise.api.dto.transaction.TransactionUpdateRequest;
import com.axel.pennywise.domain.book.BookEntity;
import com.axel.pennywise.domain.category.CategoryEntity;
import com.axel.pennywise.domain.category.CategoryRepository;
import com.axel.pennywise.domain.category.CategoryType;
import com.axel.pennywise.domain.common.MoneyLimits;
import com.axel.pennywise.domain.paymentmethod.PaymentMethodService;
import com.axel.pennywise.domain.summary.CacheEvictionService;
import com.axel.pennywise.exception.ApiException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;

@ExtendWith(MockitoExtension.class)
class TransactionServiceTest {

  @Mock private TransactionRepository repo;
  @Mock private CategoryRepository categoryRepo;
  @Mock private PaymentMethodService paymentMethodService;
  @Mock private CacheEvictionService cacheEvictionService;

  private TransactionService service;

  private UUID bookId;
  private UUID txId;

  private BookEntity book;
  private CategoryEntity category;

  @BeforeEach
  void setUp() {
    // Use a real ObjectMapper so cursor encode/decode works deterministically
    ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    service =
        new TransactionService(
            repo, categoryRepo, paymentMethodService, objectMapper, cacheEvictionService);

    bookId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    UUID catId = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
    txId = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");

    book = new BookEntity();
    book.setId(bookId);
    book.setTimezone("UTC");

    category = new CategoryEntity();
    category.setId(catId);
    category.setBook(book);
    category.setType(CategoryType.EXPENSE);
  }

  private TransactionEntity tx(UUID id, LocalDate occurredOn, OffsetDateTime createdAt) {
    TransactionEntity t = new TransactionEntity();
    t.setId(id);
    t.setBook(book);
    t.setCategory(category);
    t.setType(TransactionType.EXPENSE);
    t.setAmountMinor(3000L);
    t.setOccurredOn(occurredOn);
    t.setCreatedAt(createdAt);
    t.setUpdatedAt(createdAt);
    t.setNote("note");
    t.setVersion(0L);
    return t;
  }

  // -----------------------
  // create()
  // -----------------------

  @Test
  void create_savesAndReturnsEntity() {
    LocalDate occurredOn = LocalDate.of(2026, 1, 1);

    TransactionEntity saved = tx(txId, occurredOn, OffsetDateTime.now(ZoneOffset.UTC));
    when(repo.save(any(TransactionEntity.class))).thenReturn(saved);

    TransactionEntity result =
        service.create(book, category, TransactionType.EXPENSE, 3000L, occurredOn, "Lunch");

    assertSame(saved, result);

    verify(repo)
        .save(
            argThat(
                t ->
                    t.getBook() == book
                        && t.getCategory() == category
                        && t.getType() == TransactionType.EXPENSE
                        && Long.valueOf(3000L).equals(t.getAmountMinor())
                        && occurredOn.equals(t.getOccurredOn())
                        && "Lunch".equals(t.getNote())));
    verify(repo).sumAmountByType(book.getId(), TransactionType.EXPENSE);
    verifyNoMoreInteractions(repo, categoryRepo);
  }

  @Test
  void create_rejectsAmountThatPushesBookTotalPastAggregateLimit() {
    when(repo.sumAmountByType(book.getId(), TransactionType.EXPENSE))
        .thenReturn(MoneyLimits.MAX_AGGREGATE_AMOUNT_MINOR - 99L);

    ApiException ex =
        assertThrows(
            ApiException.class,
            () ->
                service.create(
                    book, category, TransactionType.EXPENSE, 100L, LocalDate.of(2026, 1, 1), "x"));

    assertEquals(HttpStatus.BAD_REQUEST, ex.status());
    verify(repo, never()).save(any());
  }

  @Test
  void update_aggregateCheckExcludesTheRowsOwnCurrentAmount() {
    TransactionEntity existing =
        tx(txId, LocalDate.of(2026, 1, 1), OffsetDateTime.now(ZoneOffset.UTC));
    existing.setAmountMinor(500L);
    // Stored total already holds this row's 500; raising it to 600 lands exactly on the limit.
    when(repo.sumAmountByType(existing.getBook().getId(), existing.getType()))
        .thenReturn(MoneyLimits.MAX_AGGREGATE_AMOUNT_MINOR - 100L);
    when(repo.save(any(TransactionEntity.class))).thenAnswer(inv -> inv.getArgument(0));

    service.update(existing, new TransactionUpdateRequest(null, 600L, null, null, null));

    assertEquals(600L, existing.getAmountMinor());

    TransactionEntity another =
        tx(txId, LocalDate.of(2026, 1, 1), OffsetDateTime.now(ZoneOffset.UTC));
    another.setAmountMinor(500L);
    assertThrows(
        ApiException.class,
        () -> service.update(another, new TransactionUpdateRequest(null, 601L, null, null, null)));
    assertEquals(500L, another.getAmountMinor());
  }

  @Test
  void create_throwsBadRequest_whenAmountNonPositive() {
    ApiException ex =
        assertThrows(
            ApiException.class,
            () ->
                service.create(
                    book, category, TransactionType.EXPENSE, 0L, LocalDate.of(2026, 1, 1), "x"));

    assertEquals("amountMinor must be > 0", ex.getMessage());
    verifyNoInteractions(repo, categoryRepo);
  }

  @Test
  void create_rejectsCategoryWhoseTypeDoesNotMatchTransaction() {
    category.setType(CategoryType.INCOME);

    ApiException ex =
        assertThrows(
            ApiException.class,
            () ->
                service.create(
                    book,
                    category,
                    TransactionType.EXPENSE,
                    3000L,
                    LocalDate.of(2026, 1, 1),
                    "Lunch"));

    assertEquals("Category type must match transaction type", ex.getMessage());
    assertEquals(HttpStatus.BAD_REQUEST, ex.status());
    verifyNoInteractions(repo, categoryRepo);
  }

  @Test
  void create_derivesOccurredOnInBookTimezoneFromOccurredAt() {
    book.setTimezone("America/Chicago");
    OffsetDateTime occurredAt = OffsetDateTime.parse("2026-02-01T04:30:00Z");
    when(repo.save(any(TransactionEntity.class)))
        .thenAnswer(invocation -> invocation.getArgument(0));

    TransactionEntity saved =
        service.create(
            book,
            category,
            TransactionType.EXPENSE,
            3000L,
            null,
            "Late dinner",
            null,
            null,
            null,
            occurredAt,
            null);

    assertEquals(LocalDate.of(2026, 1, 31), saved.getOccurredOn());
    assertEquals(occurredAt, saved.getOccurredAt());
    verify(repo).sumAmountByType(book.getId(), TransactionType.EXPENSE);
    verify(repo).save(saved);
    verifyNoMoreInteractions(repo, categoryRepo);
  }

  @Test
  void create_rejectsInvalidBookTimezoneInsteadOfFallingBackToUtc() {
    book.setTimezone("Not/A_Timezone");

    ApiException ex =
        assertThrows(
            ApiException.class,
            () ->
                service.create(
                    book,
                    category,
                    TransactionType.EXPENSE,
                    3000L,
                    null,
                    "Late dinner",
                    null,
                    null,
                    null,
                    OffsetDateTime.parse("2026-02-01T04:30:00Z"),
                    null));

    assertEquals(HttpStatus.BAD_REQUEST, ex.status());
    assertEquals("Invalid book timezone", ex.getMessage());
    verifyNoInteractions(repo, categoryRepo);
  }

  // -----------------------
  // update()
  // -----------------------

  @Test
  void update_updatesFieldsAndSaves() {
    TransactionEntity existing =
        tx(txId, LocalDate.of(2026, 1, 1), OffsetDateTime.now(ZoneOffset.UTC));
    category.setType(CategoryType.INCOME);

    TransactionUpdateRequest req =
        new TransactionUpdateRequest(
            TransactionType.INCOME, 9000L, LocalDate.of(2026, 1, 15), null, "Updated note");

    when(repo.save(existing)).thenReturn(existing);

    TransactionEntity result = service.update(existing, req);

    assertSame(existing, result);
    assertEquals(TransactionType.INCOME, existing.getType());
    assertEquals(9000L, existing.getAmountMinor());
    assertEquals(LocalDate.of(2026, 1, 15), existing.getOccurredOn());
    assertEquals("Updated note", existing.getNote());

    verify(repo).sumAmountByType(existing.getBook().getId(), existing.getType());
    verify(repo).save(existing);
    verifyNoMoreInteractions(repo, categoryRepo);
  }

  @Test
  void update_throwsBadRequest_whenAmountNonPositive() {
    TransactionEntity existing =
        tx(txId, LocalDate.of(2026, 1, 1), OffsetDateTime.now(ZoneOffset.UTC));

    TransactionUpdateRequest req = new TransactionUpdateRequest(null, 0L, null, null, null);

    ApiException ex = assertThrows(ApiException.class, () -> service.update(existing, req));

    assertEquals("amountMinor must be > 0", ex.getMessage());
    verifyNoInteractions(repo, categoryRepo);
  }

  @Test
  void update_changesCategory_whenProvidedAndFound() {
    TransactionEntity existing =
        tx(txId, LocalDate.of(2026, 1, 1), OffsetDateTime.now(ZoneOffset.UTC));

    UUID newCatId = UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd");
    CategoryEntity newCat = new CategoryEntity();
    newCat.setId(newCatId);
    newCat.setBook(book);
    newCat.setType(CategoryType.EXPENSE);

    when(categoryRepo.findByIdAndBook_IdAndDeletedAtIsNull(newCatId, bookId))
        .thenReturn(Optional.of(newCat));
    when(repo.save(existing)).thenReturn(existing);

    TransactionUpdateRequest req = new TransactionUpdateRequest(null, null, null, newCatId, null);

    TransactionEntity result = service.update(existing, req);

    assertSame(existing, result);
    assertSame(newCat, existing.getCategory());

    verify(categoryRepo).findByIdAndBook_IdAndDeletedAtIsNull(newCatId, bookId);
    verify(repo).save(existing);
    verifyNoMoreInteractions(repo, categoryRepo);
  }

  @Test
  void update_throwsNotFound_whenCategoryMissing() {
    TransactionEntity existing =
        tx(txId, LocalDate.of(2026, 1, 1), OffsetDateTime.now(ZoneOffset.UTC));

    UUID newCatId = UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd");
    when(categoryRepo.findByIdAndBook_IdAndDeletedAtIsNull(newCatId, bookId))
        .thenReturn(Optional.empty());

    TransactionUpdateRequest req = new TransactionUpdateRequest(null, null, null, newCatId, null);

    ApiException ex = assertThrows(ApiException.class, () -> service.update(existing, req));
    assertEquals("Category not found", ex.getMessage());

    verify(categoryRepo).findByIdAndBook_IdAndDeletedAtIsNull(newCatId, bookId);
    verifyNoMoreInteractions(categoryRepo);
    verifyNoInteractions(repo);
  }

  @Test
  void update_rejectsTypeThatDoesNotMatchExistingCategory() {
    TransactionEntity existing =
        tx(txId, LocalDate.of(2026, 1, 1), OffsetDateTime.now(ZoneOffset.UTC));
    TransactionUpdateRequest req =
        new TransactionUpdateRequest(TransactionType.INCOME, null, null, null, null);

    ApiException ex = assertThrows(ApiException.class, () -> service.update(existing, req));

    assertEquals("Category type must match transaction type", ex.getMessage());
    assertEquals(HttpStatus.BAD_REQUEST, ex.status());
    assertEquals(TransactionType.EXPENSE, existing.getType());
    verifyNoInteractions(repo, categoryRepo);
  }

  @Test
  void update_rejectsCategoryThatDoesNotMatchExistingTransactionType() {
    TransactionEntity existing =
        tx(txId, LocalDate.of(2026, 1, 1), OffsetDateTime.now(ZoneOffset.UTC));
    UUID newCatId = UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd");
    CategoryEntity incomeCategory = new CategoryEntity();
    incomeCategory.setId(newCatId);
    incomeCategory.setBook(book);
    incomeCategory.setType(CategoryType.INCOME);
    when(categoryRepo.findByIdAndBook_IdAndDeletedAtIsNull(newCatId, bookId))
        .thenReturn(Optional.of(incomeCategory));

    TransactionUpdateRequest req = new TransactionUpdateRequest(null, null, null, newCatId, null);

    ApiException ex = assertThrows(ApiException.class, () -> service.update(existing, req));

    assertEquals("Category type must match transaction type", ex.getMessage());
    assertEquals(HttpStatus.BAD_REQUEST, ex.status());
    assertSame(category, existing.getCategory());
    verify(categoryRepo).findByIdAndBook_IdAndDeletedAtIsNull(newCatId, bookId);
    verifyNoInteractions(repo);
  }

  @Test
  void update_derivesOccurredOnInBookTimezoneFromOccurredAt() {
    book.setTimezone("America/Chicago");
    TransactionEntity existing =
        tx(txId, LocalDate.of(2026, 1, 1), OffsetDateTime.now(ZoneOffset.UTC));
    OffsetDateTime occurredAt = OffsetDateTime.parse("2026-02-01T04:30:00Z");
    TransactionUpdateRequest req =
        new TransactionUpdateRequest(null, null, null, null, null, null, null, occurredAt);
    when(repo.save(existing)).thenReturn(existing);

    TransactionEntity updated = service.update(existing, req);

    assertEquals(LocalDate.of(2026, 1, 31), updated.getOccurredOn());
    assertEquals(occurredAt, updated.getOccurredAt());
    verify(repo).save(existing);
    verifyNoMoreInteractions(repo, categoryRepo);
  }

  @Test
  void update_rejectsOccurredOnThatDisagreesWithOccurredAtInBookTimezone() {
    book.setTimezone("America/Chicago");
    TransactionEntity existing =
        tx(txId, LocalDate.of(2026, 1, 1), OffsetDateTime.now(ZoneOffset.UTC));
    OffsetDateTime occurredAt = OffsetDateTime.parse("2026-02-01T04:30:00Z"); // Jan 31 in Chicago
    TransactionUpdateRequest req =
        new TransactionUpdateRequest(
            null, null, LocalDate.of(2026, 2, 1), null, null, null, null, occurredAt);

    ApiException ex = assertThrows(ApiException.class, () -> service.update(existing, req));

    assertEquals(HttpStatus.BAD_REQUEST, ex.status());
    assertEquals(LocalDate.of(2026, 1, 1), existing.getOccurredOn());
    verifyNoInteractions(repo);
  }

  @Test
  void update_acceptsAgreeingOccurredOnAndOccurredAt_andStoresUtcInstant() {
    book.setTimezone("America/Chicago");
    TransactionEntity existing =
        tx(txId, LocalDate.of(2026, 1, 1), OffsetDateTime.now(ZoneOffset.UTC));
    OffsetDateTime occurredAt = OffsetDateTime.parse("2026-01-31T22:30:00-06:00");
    TransactionUpdateRequest req =
        new TransactionUpdateRequest(
            null, null, LocalDate.of(2026, 1, 31), null, null, null, null, occurredAt);
    when(repo.save(existing)).thenReturn(existing);

    service.update(existing, req);

    assertEquals(LocalDate.of(2026, 1, 31), existing.getOccurredOn());
    assertEquals(occurredAt.toInstant(), existing.getOccurredAt().toInstant());
    assertEquals(ZoneOffset.UTC, existing.getOccurredAt().getOffset());
  }

  @Test
  void update_explicitNullClearsNullableFields_omittedLeavesThem() {
    TransactionEntity existing =
        tx(txId, LocalDate.of(2026, 1, 1), OffsetDateTime.now(ZoneOffset.UTC));
    existing.setTitle("Coffee");
    existing.setNote("with milk");
    existing.setPaymentMethod(PaymentMethod.CARD);
    when(repo.save(existing)).thenReturn(existing);

    service.update(
        existing,
        new TransactionUpdateRequest(
            null, null, null, null, null, Optional.empty(), Optional.empty(), null, null));

    assertNull(existing.getTitle());
    assertNull(existing.getPaymentMethod());
    assertEquals("with milk", existing.getNote());
  }

  @Test
  void update_blankStringsClearTitleAndNote() {
    TransactionEntity existing =
        tx(txId, LocalDate.of(2026, 1, 1), OffsetDateTime.now(ZoneOffset.UTC));
    existing.setTitle("Coffee");
    when(repo.save(existing)).thenReturn(existing);

    service.update(
        existing,
        new TransactionUpdateRequest(
            null, null, null, null, Optional.of("  "), Optional.of(""), null, null, null));

    assertNull(existing.getTitle());
    assertNull(existing.getNote());
  }

  @Test
  void update_rejectsAmountAboveSupportedMaximum() {
    TransactionEntity existing =
        tx(txId, LocalDate.of(2026, 1, 1), OffsetDateTime.now(ZoneOffset.UTC));
    TransactionUpdateRequest req =
        new TransactionUpdateRequest(
            null, MoneyLimits.MAX_TRANSACTION_AMOUNT_MINOR + 1, null, null, null);

    ApiException ex = assertThrows(ApiException.class, () -> service.update(existing, req));

    assertEquals(HttpStatus.BAD_REQUEST, ex.status());
    verifyNoInteractions(repo);
  }

  @Test
  void update_rejectsExplicitNullOnRequiredField() {
    TransactionEntity existing =
        tx(txId, LocalDate.of(2026, 1, 1), OffsetDateTime.now(ZoneOffset.UTC));
    TransactionUpdateRequest req =
        new TransactionUpdateRequest(
            Optional.empty(), null, null, null, null, null, null, null, null);

    ApiException ex = assertThrows(ApiException.class, () -> service.update(existing, req));

    assertEquals(HttpStatus.BAD_REQUEST, ex.status());
    assertEquals("Field must not be null: type", ex.getMessage());
    assertEquals("type", ex.details().get(0).get("field"));
    verifyNoInteractions(repo, categoryRepo);
  }

  @Test
  void create_rejectsOccurredOnThatDisagreesWithOccurredAt() {
    book.setTimezone("America/Chicago");
    OffsetDateTime occurredAt = OffsetDateTime.parse("2026-02-01T04:30:00Z");

    ApiException ex =
        assertThrows(
            ApiException.class,
            () ->
                service.create(
                    book,
                    category,
                    TransactionType.EXPENSE,
                    3000L,
                    LocalDate.of(2026, 2, 1),
                    null,
                    null,
                    null,
                    null,
                    occurredAt,
                    null));

    assertEquals(HttpStatus.BAD_REQUEST, ex.status());
    verifyNoInteractions(repo);
  }

  // -----------------------
  // softDelete()
  // -----------------------

  @Test
  void softDelete_setsDeletedAtIfNull_andSaves() {
    TransactionEntity existing =
        tx(txId, LocalDate.of(2026, 1, 1), OffsetDateTime.now(ZoneOffset.UTC));
    existing.setDeletedAt(null);

    when(repo.save(existing)).thenReturn(existing);

    service.softDelete(existing);

    assertNotNull(existing.getDeletedAt());
    verify(repo).save(existing);
    verifyNoMoreInteractions(repo, categoryRepo);
  }

  @Test
  void softDelete_doesNotOverwriteDeletedAt_ifAlreadySet() {
    TransactionEntity existing =
        tx(txId, LocalDate.of(2026, 1, 1), OffsetDateTime.now(ZoneOffset.UTC));
    OffsetDateTime already = OffsetDateTime.of(2026, 1, 2, 0, 0, 0, 0, ZoneOffset.UTC);
    existing.setDeletedAt(already);

    when(repo.save(existing)).thenReturn(existing);

    service.softDelete(existing);

    assertEquals(already, existing.getDeletedAt());
    verify(repo).save(existing);
    verifyNoMoreInteractions(repo, categoryRepo);
  }

  // -----------------------
  // list()
  // -----------------------

  @Test
  void list_firstPage_returnsRows_andGeneratesNextCursorWhenMoreThanPageSize() {
    // limit=2, repo returns 3 => nextCursor should be present, items trimmed to 2
    int limit = 2;

    // Build 3 rows ordered as service expects (last row used for cursor)
    TransactionEntity r1 =
        tx(
            UUID.fromString("10000000-0000-0000-0000-000000000001"),
            LocalDate.of(2026, 1, 10),
            OffsetDateTime.parse("2026-01-10T10:00:00Z"));
    TransactionEntity r2 =
        tx(
            UUID.fromString("10000000-0000-0000-0000-000000000002"),
            LocalDate.of(2026, 1, 9),
            OffsetDateTime.parse("2026-01-09T10:00:00Z"));
    TransactionEntity r3 =
        tx(
            UUID.fromString("10000000-0000-0000-0000-000000000003"),
            LocalDate.of(2026, 1, 8),
            OffsetDateTime.parse("2026-01-08T10:00:00Z"));

    when(repo.listForBookFirstPage(
            eq(bookId),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            any(Pageable.class)))
        .thenReturn(List.of(r1, r2, r3));

    // Build filter (adjust constructor/order to match your TransactionListFilter)
    TransactionListFilter f =
        new TransactionListFilter(
            bookId, null, null, null, null, null, limit, null, null, null, null);

    CursorPage<TransactionEntity> page = service.list(f);

    assertEquals(2, page.items().size());
    assertNotNull(page.nextCursor());

    verify(repo)
        .listForBookFirstPage(
            eq(bookId),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            any(Pageable.class));
    verifyNoMoreInteractions(repo, categoryRepo);
  }

  @Test
  void list_afterCursor_usesAfterCursorRepoMethod() {
    int limit = 2;

    // Create 2 rows (no next cursor needed)
    TransactionEntity r1 =
        tx(
            UUID.fromString("20000000-0000-0000-0000-000000000001"),
            LocalDate.of(2026, 1, 10),
            OffsetDateTime.parse("2026-01-10T10:00:00Z"));
    TransactionEntity r2 =
        tx(
            UUID.fromString("20000000-0000-0000-0000-000000000002"),
            LocalDate.of(2026, 1, 9),
            OffsetDateTime.parse("2026-01-09T10:00:00Z"));

    when(repo.listForBookFirstPage(
            eq(bookId),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            any(Pageable.class)))
        .thenReturn(
            List.of(
                r1,
                r2,
                tx(
                    UUID.fromString("20000000-0000-0000-0000-000000000003"),
                    LocalDate.of(2026, 1, 8),
                    OffsetDateTime.parse("2026-01-08T10:00:00Z"))));

    TransactionListFilter seed =
        new TransactionListFilter(bookId, null, null, null, null, null, 2, null, null, null, null);
    String cursor = service.list(seed).nextCursor();
    assertNotNull(cursor);

    // Now set up after-cursor behavior
    reset(repo);
    when(repo.listForBookAfterCursor(
            eq(bookId),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            any(LocalDate.class),
            any(OffsetDateTime.class),
            any(UUID.class),
            any(Pageable.class)))
        .thenReturn(List.of(r1, r2));

    TransactionListFilter f =
        new TransactionListFilter(
            bookId, null, null, null, null, null, limit, cursor, null, null, null);
    CursorPage<TransactionEntity> page = service.list(f);

    assertEquals(2, page.items().size());
    assertNull(page.nextCursor());

    verify(repo)
        .listForBookAfterCursor(
            eq(bookId),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            any(LocalDate.class),
            any(OffsetDateTime.class),
            any(UUID.class),
            any(Pageable.class));
    verifyNoMoreInteractions(repo, categoryRepo);
  }

  @Test
  void list_throwsBadRequest_whenCursorInvalid() {
    TransactionListFilter f =
        new TransactionListFilter(
            bookId, null, null, null, null, null, 50, "not-base64", null, null, null);

    ApiException ex = assertThrows(ApiException.class, () -> service.list(f));
    assertEquals("Invalid cursor", ex.getMessage());

    verifyNoInteractions(repo, categoryRepo);
  }
}
