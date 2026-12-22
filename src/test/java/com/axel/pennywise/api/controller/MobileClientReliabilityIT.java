package com.axel.pennywise.api.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.axel.pennywise.domain.transaction.query.AbstractPostgresIT;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {"app.security.auth-enabled=true", "app.admission.enabled=true"})
class MobileClientReliabilityIT extends AbstractPostgresIT {
  private static final int LAUNCH_REQUESTS = 8;

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;
  @Autowired JdbcTemplate jdbc;

  private String subject;
  private String book;
  private JsonNode food;

  @BeforeEach
  void createBook() throws Exception {
    subject = "mobile-" + UUID.randomUUID();
    book =
        body(call(
                HttpMethod.POST,
                "/v1/books",
                Map.of(
                    "name", "Home",
                    "currencyCode", "USD",
                    "timezone", "America/New_York",
                    "openingBalanceMinor", 0)))
            .get("id")
            .asText();
    food = category("Food");
  }

  @Test
  void launchBurstIsServedInsteadOfRejected() throws Exception {
    var paths =
        List.of(
            "/v1/me",
            "/v1/books",
            path("/categories"),
            path("/budgets?month=2026-12"),
            path("/balance"),
            path("/summary/monthly?month=2026-12"),
            path("/transactions?limit=4"),
            path("/summary/range?startDate=2026-12-14&endDate=2026-12-20"));
    assertThat(paths).hasSize(LAUNCH_REQUESTS);

    var statuses =
        concurrently(LAUNCH_REQUESTS, i -> call(HttpMethod.GET, paths.get(i), null).getStatus());

    assertThat(statuses).containsOnly(200);
  }

  @Test
  void concurrentRetriesOfOneSaveCreateOneTransaction() throws Exception {
    var payload =
        Map.of(
            "type",
            "EXPENSE",
            "amountMinor",
            777,
            "occurredOn",
            "2026-12-20",
            "categoryId",
            food.get("id").asText());

    var responses =
        concurrently(
            3,
            i ->
                call(
                    HttpMethod.POST,
                    path("/transactions"),
                    payload,
                    "Idempotency-Key",
                    "one-save"));

    assertThat(responses).extracting(MockHttpServletResponse::getStatus).containsOnly(201);
    assertThat(responses)
        .extracting(MockHttpServletResponse::getContentAsString)
        .containsOnly(responses.getFirst().getContentAsString());
    assertThat(
            jdbc.queryForObject(
                "select count(*) from expense_tracker.transactions where book_id = ?",
                Integer.class,
                UUID.fromString(book)))
        .isEqualTo(1);
  }

  @Test
  void createdTransactionMatchesALaterRead() throws Exception {
    var created =
        body(
            call(
                HttpMethod.POST,
                path("/transactions"),
                Map.of(
                    "type",
                    "EXPENSE",
                    "amountMinor",
                    100,
                    "occurredOn",
                    "2026-12-20",
                    "categoryId",
                    food.get("id").asText()),
                "Idempotency-Key",
                "date-only"));

    assertThat(created.get("occurredAt").asText()).isEqualTo("2026-12-20T05:00:00Z");
    assertThat(
            body(call(HttpMethod.GET, path("/transactions/" + created.get("id").asText()), null)))
        .isEqualTo(created);
  }

  @Test
  void concurrentEditsOfOneVersionReportAVersionMismatch() throws Exception {
    var tx =
        body(
            call(
                HttpMethod.POST,
                path("/transactions"),
                Map.of(
                    "type",
                    "EXPENSE",
                    "amountMinor",
                    50,
                    "occurredOn",
                    "2026-12-20",
                    "categoryId",
                    food.get("id").asText()),
                "Idempotency-Key",
                "edited"));

    var statuses =
        concurrently(
            3,
            i ->
                call(
                        HttpMethod.PATCH,
                        path("/transactions/" + tx.get("id").asText()),
                        Map.of("amountMinor", 60 + i),
                        "If-Match",
                        "\"0\"")
                    .getStatus());

    assertThat(statuses).containsOnly(200, 412).containsOnlyOnce(200);
  }

  @Test
  void concurrentDuplicateCategoriesReportAConflict() throws Exception {
    var statuses =
        concurrently(
            3,
            i ->
                call(
                        HttpMethod.POST,
                        path("/categories"),
                        Map.of("type", "EXPENSE", "name", "Pets"))
                    .getStatus());

    assertThat(statuses).containsOnly(201, 409).containsOnlyOnce(201);
  }

  @Test
  void categoryRenameCanChangeOnlyLetterCase() throws Exception {
    var renamed =
        call(
            HttpMethod.PATCH,
            path("/categories/" + food.get("id").asText()),
            Map.of("name", "FOOD"),
            "If-Match",
            "\"0\"");

    assertThat(body(renamed).get("name").asText()).isEqualTo("FOOD");
    assertThat(category("FOOD").get("id")).isEqualTo(food.get("id"));
  }

  @Test
  void deletingACategoryRemovesItsBudgetFromTheList() throws Exception {
    var budgets = path("/budgets?month=2026-12");
    var id = food.get("id").asText();
    call(HttpMethod.PUT, path("/budgets/" + id + "?month=2026-12"), Map.of("amountMinor", 5000));
    assertThat(body(call(HttpMethod.GET, budgets, null)).get("items")).hasSize(1);

    var deleted = call(HttpMethod.DELETE, path("/categories/" + id), null, "If-Match", "\"0\"");

    assertThat(deleted.getStatus()).isEqualTo(204);
    assertThat(body(call(HttpMethod.GET, budgets, null)).get("items")).isEmpty();
  }

  @Test
  void supportMessageIsStoredOnceAcrossRetries() throws Exception {
    var message = Map.of("subject", " Help ", "message", " Export is empty ");
    for (int attempt = 0; attempt < 2; attempt++) {
      assertThat(
              call(
                      HttpMethod.POST,
                      "/v1/support/contact",
                      message,
                      "Idempotency-Key",
                      "support-" + subject)
                  .getStatus())
          .isEqualTo(204);
    }

    assertThat(
            jdbc.queryForList(
                "select m.subject, m.message from expense_tracker.support_messages m"
                    + " join expense_tracker.users u on u.id = m.user_id where u.auth_subject = ?",
                subject))
        .containsExactly(Map.of("subject", "Help", "message", "Export is empty"));
  }

  @Test
  void textTheDatabaseCannotStoreIsRejected() throws Exception {
    var response =
        call(
            HttpMethod.POST,
            path("/transactions"),
            Map.of(
                "type", "EXPENSE",
                "amountMinor", 5,
                "occurredOn", "2026-12-20",
                "categoryId", food.get("id").asText(),
                "note", "a\u0000b"),
            "Idempotency-Key",
            "null-character");

    assertThat(response.getStatus()).isEqualTo(400);
  }

  @Test
  void blankSupportMessageIsRejected() throws Exception {
    var response =
        call(
            HttpMethod.POST,
            "/v1/support/contact",
            Map.of("subject", " ", "message", "Hi"),
            "Idempotency-Key",
            "blank");

    assertThat(response.getStatus()).isEqualTo(400);
  }

  private String path(String suffix) {
    return "/v1/books/" + book + suffix;
  }

  private JsonNode category(String name) throws Exception {
    var items = body(call(HttpMethod.GET, path("/categories"), null)).get("items");
    return StreamSupport.stream(items.spliterator(), false)
        .filter(c -> c.get("name").asText().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private JsonNode body(MockHttpServletResponse response) throws Exception {
    return json.readTree(response.getContentAsString());
  }

  private MockHttpServletResponse call(
      HttpMethod method, String path, Object body, String... header) throws Exception {
    var builder = request(method, path).with(jwt().jwt(j -> j.subject(subject)));
    if (body != null) {
      builder.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
    }
    if (header.length == 2) builder.header(header[0], header[1]);
    return mvc.perform(builder).andReturn().getResponse();
  }

  private interface Request<T> {
    T send(int index) throws Exception;
  }

  private static <T> List<T> concurrently(int count, Request<T> request) throws Exception {
    var start = new CyclicBarrier(count);
    try (var workers = Executors.newFixedThreadPool(count)) {
      var pending = new ArrayList<Future<T>>();
      for (int i = 0; i < count; i++) {
        int index = i;
        Callable<T> task =
            () -> {
              start.await();
              return request.send(index);
            };
        pending.add(workers.submit(task));
      }
      var results = new ArrayList<T>();
      for (var future : pending) results.add(future.get());
      return results;
    }
  }
}
