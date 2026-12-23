package com.axel.pennywise.api.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.axel.pennywise.domain.transaction.query.AbstractPostgresIT;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {"app.security.auth-enabled=true", "app.rate-limit.enabled=false"})
class PaymentMethodIT extends AbstractPostgresIT {
  private static final String METHODS = "/v1/payment-methods";
  private static final int LIMIT = 30;

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;

  private String me;
  private String book;
  private String category;

  @BeforeEach
  void createLedger() throws Exception {
    me = "payer-" + UUID.randomUUID();
    book = createBook(me);
    category = expenseCategory(me, book);
  }

  @Test
  void methodsAreListedInOrderAndCanBeEdited() throws Exception {
    JsonNode amex = method("  Amex   Gold ", "CARD");
    JsonNode joint = method("Joint account", "BANK_TRANSFER");
    assertThat(amex.get("name").asText()).isEqualTo("Amex Gold");
    assertThat(names()).containsExactly("Amex Gold", "Joint account");

    var edited = edit(joint, Map.of("name", "House", "sortOrder", -1));

    assertThat(edited.getStatus()).isEqualTo(200);
    assertThat(edited.getHeader("ETag")).isEqualTo("\"1\"");
    assertThat(body(edited).get("kind").asText()).isEqualTo("BANK_TRANSFER");
    assertThat(names()).containsExactly("House", "Amex Gold");
  }

  @Test
  void staleOrEmptyEditsAreRejected() throws Exception {
    String path = METHODS + "/" + method("Amex", "CARD").get("id").asText();

    assertThat(call(HttpMethod.PATCH, path, Map.of("name", "A"), "If-Match", "\"7\"").getStatus())
        .isEqualTo(412);
    assertThat(call(HttpMethod.PATCH, path, Map.of(), "If-Match", "\"0\"").getStatus())
        .isEqualTo(400);
    assertThat(call(HttpMethod.DELETE, path, null, "If-Match", "\"7\"").getStatus()).isEqualTo(412);
  }

  @Test
  void namesAreUniqueIgnoringCaseAmongActiveMethods() throws Exception {
    JsonNode amex = method("Amex Gold", "CARD");
    JsonNode other = method("Other card", "CARD");

    assertThat(create("AMEX gold", "WALLET").getStatus()).isEqualTo(409);
    assertThat(edit(other, Map.of("name", "amex GOLD")).getStatus()).isEqualTo(409);
    assertThat(edit(amex, Map.of("name", "AMEX GOLD")).getStatus()).isEqualTo(200);

    assertThat(delete(amex, "\"1\"").getStatus()).isEqualTo(204);
    assertThat(create("Amex Gold", "CARD").getStatus()).isEqualTo(201);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        " ",
        "Card",
        "bank transfer",
        "BANK-TRANSFER",
        "other",
        "12345678901234567890123456789012345678901"
      })
  void unusableNamesAreRejected(String name) throws Exception {
    assertThat(create(name, "CARD").getStatus()).isEqualTo(400);
    assertThat(edit(method("Fine", "CARD"), Map.of("name", name)).getStatus()).isEqualTo(400);
  }

  @Test
  void fortyCharactersAreAccepted() throws Exception {
    assertThat(create("x".repeat(40), "CARD").getStatus()).isEqualTo(201);
  }

  @Test
  void simultaneousCreatesCannotPassTheLimit() throws Exception {
    for (int i = 1; i < LIMIT; i++) method("Method " + i, "CARD");

    var start = new CyclicBarrier(2);
    var statuses = new ArrayList<Integer>();
    try (var workers = Executors.newFixedThreadPool(2)) {
      var pending = new ArrayList<Future<Integer>>();
      for (String name : List.of("Last A", "Last B")) {
        pending.add(
            workers.submit(
                () -> {
                  start.await();
                  return create(name, "CARD").getStatus();
                }));
      }
      for (var future : pending) statuses.add(future.get());
    }

    assertThat(statuses).containsExactlyInAnyOrder(201, 409);
    assertThat(names()).hasSize(LIMIT);
  }

  @Test
  void aRequestThatSendsOnlyTheEnumStillWorks() throws Exception {
    assertPaidWith(transaction(Map.of("paymentMethod", "WALLET")), "WALLET", null, null);
  }

  @Test
  void aCustomMethodDecidesTheEnumEvenWhenBothAreSent() throws Exception {
    String id = method("Amex Gold", "CARD").get("id").asText();
    Map<String, Object> both = Map.of("paymentMethodId", id, "paymentMethod", "CASH");

    assertPaidWith(transaction(Map.of("paymentMethodId", id)), "CARD", id, "Amex Gold");
    assertPaidWith(transaction(both), "CARD", id, "Amex Gold");
    assertPaidWith(patch(transaction(Map.of()), both), "CARD", id, "Amex Gold");
  }

  @Test
  void updatesChangeTheCustomMethodOnlyWhenPaymentIsSent() throws Exception {
    String id = method("Amex Gold", "CARD").get("id").asText();
    Map<String, Object> custom = Map.of("paymentMethodId", id);
    JsonNode tx = transaction(custom);

    assertPaidWith(patch(tx, Map.of("title", "Dinner")), "CARD", id, "Amex Gold");
    assertPaidWith(patch(tx, Map.of("paymentMethod", "CASH")), "CASH", null, null);

    patch(tx, custom);
    assertPaidWith(patch(tx, cleared("paymentMethodId")), "CARD", null, null);

    patch(tx, custom);
    assertPaidWith(patch(tx, cleared("paymentMethod")), null, null, null);
  }

  @Test
  void anotherUsersMethodLooksLikeAMissingOne() throws Exception {
    String owned = method("Mine", "CARD").get("id").asText();
    String stranger = "stranger-" + UUID.randomUUID();
    String strangerBook = createBook(stranger);
    String strangerCategory = expenseCategory(stranger, strangerBook);
    String txPath = "/v1/books/" + strangerBook + "/transactions";
    JsonNode strangerTx =
        body(
            callAs(
                stranger,
                HttpMethod.POST,
                txPath,
                expense(strangerCategory, Map.of()),
                "Idempotency-Key",
                "plain"));

    for (String id : List.of(owned, UUID.randomUUID().toString())) {
      Map<String, Object> payment = Map.of("paymentMethodId", id);
      var responses =
          List.of(
              callAs(
                  stranger,
                  HttpMethod.POST,
                  txPath,
                  expense(strangerCategory, payment),
                  "Idempotency-Key",
                  id),
              callAs(
                  stranger,
                  HttpMethod.PATCH,
                  txPath + "/" + strangerTx.get("id").asText(),
                  payment,
                  "If-Match",
                  "\"0\""),
              callAs(
                  stranger,
                  HttpMethod.PATCH,
                  METHODS + "/" + id,
                  Map.of("name", "Taken"),
                  "If-Match",
                  "\"0\""),
              callAs(stranger, HttpMethod.DELETE, METHODS + "/" + id, null, "If-Match", "\"0\""));
      for (var response : responses) {
        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(body(response).at("/error/message").asText())
            .isEqualTo("Payment method not found");
      }
    }

    assertThat(names()).containsExactly("Mine");
  }

  @Test
  void aDeletedMethodKeepsItsNameOnPastTransactions() throws Exception {
    JsonNode amex = method("Amex Gold", "CARD");
    String id = amex.get("id").asText();
    JsonNode tx = transaction(Map.of("paymentMethodId", id));

    assertThat(delete(amex, "\"0\"").getStatus()).isEqualTo(204);

    assertThat(names()).isEmpty();
    assertPaidWith(read(tx), "CARD", id, "Amex Gold");
    JsonNode listed = body(call(HttpMethod.GET, path("/transactions"), null));
    assertPaidWith(listed.at("/page/items/0"), "CARD", id, "Amex Gold");
    assertPaidWith(patch(tx, Map.of("paymentMethodId", id, "title", "x")), "CARD", id, "Amex Gold");
    assertThat(save(Map.of("paymentMethodId", id)).getStatus()).isEqualTo(404);
  }

  @Test
  void changingTheKindUpdatesPastTransactions() throws Exception {
    JsonNode method = method("Revolut", "CARD");
    String id = method.get("id").asText();
    JsonNode tx = transaction(Map.of("paymentMethodId", id));

    assertThat(edit(method, Map.of("kind", "WALLET")).getStatus()).isEqualTo(200);

    assertPaidWith(read(tx), "WALLET", id, "Revolut");
  }

  @Test
  void filtersFindCustomMethodsByIdAndByKind() throws Exception {
    String amex = method("Amex Gold", "CARD").get("id").asText();
    String visa = method("Visa", "CARD").get("id").asText();
    transaction(Map.of("paymentMethodId", amex));
    transaction(Map.of("paymentMethodId", visa));
    transaction(Map.of("paymentMethod", "CARD"));
    transaction(Map.of());

    assertThat(count("paymentMethodId", "EQ", amex)).isEqualTo(1);
    assertThat(count("paymentMethodId", "IN", List.of(amex, visa))).isEqualTo(2);
    assertThat(count("paymentMethodId", "NE", amex)).isEqualTo(1);
    assertThat(count("paymentMethodId", "IS_NULL", null)).isEqualTo(2);
    assertThat(count("paymentMethod", "EQ", "CARD")).isEqualTo(3);

    var analysis = new HashMap<>(filter("paymentMethodId", "EQ", amex));
    analysis.put("window", Map.of("startDate", "2026-12-01", "endDate", "2026-12-31"));
    analysis.put("bucket", "MONTH");
    var analyzed = call(HttpMethod.POST, path("/transactions/analyze"), analysis);
    assertThat(analyzed.getStatus()).as(analyzed.getContentAsString()).isEqualTo(200);
    assertThat(body(analyzed).at("/largestExpense/paymentMethodName").asText())
        .isEqualTo("Amex Gold");
  }

  @Test
  void exportAndImportKeepTheCustomName() throws Exception {
    JsonNode amex = method("Amex Gold", "CARD");
    String id = amex.get("id").asText();
    transaction(Map.of("paymentMethodId", id));

    byte[] full = download(HttpMethod.GET, "/transactions/export", null);
    byte[] filtered =
        download(
            HttpMethod.POST, "/transactions/export/query", filter("paymentMethodId", "EQ", id));
    assertThat(paymentCell(full)).isEqualTo("Amex Gold");
    assertThat(paymentCell(filtered)).isEqualTo("Amex Gold");

    assertThat(edit(amex, Map.of("name", "AMEX gold")).getStatus()).isEqualTo(200);
    assertPaidWith(importIntoNewBook(full), "CARD", id, "AMEX gold");
  }

  @Test
  void importsFallBackToTheBuiltInMethods() throws Exception {
    assertPaidWith(importIntoNewBook(sheetPaidWith("bank transfer")), "BANK_TRANSFER", null, null);
    assertPaidWith(importIntoNewBook(sheetPaidWith("Unknown bank")), "OTHER", null, null);
    assertPaidWith(importIntoNewBook(sheetPaidWith("")), null, null, null);
  }

  private void assertPaidWith(JsonNode tx, String kind, String id, String name) {
    assertThat(text(tx, "paymentMethod")).isEqualTo(kind);
    assertThat(text(tx, "paymentMethodId")).isEqualTo(id);
    assertThat(text(tx, "paymentMethodName")).isEqualTo(name);
  }

  private static String text(JsonNode node, String field) {
    assertThat(node.has(field)).as("%s in %s", field, node).isTrue();
    return node.get(field).isNull() ? null : node.get(field).asText();
  }

  private static Map<String, Object> cleared(String field) {
    var changes = new HashMap<String, Object>();
    changes.put(field, null);
    return changes;
  }

  private JsonNode importIntoNewBook(byte[] workbook) throws Exception {
    String target = createBook(me);
    var response =
        mvc.perform(
                multipart("/v1/books/" + target + "/transactions/import")
                    .file(new MockMultipartFile("file", "t.xlsx", null, workbook))
                    .with(jwt().jwt(j -> j.subject(me))))
            .andReturn()
            .getResponse();
    assertThat(body(response).get("importedCount").asInt()).isEqualTo(1);
    return body(call(HttpMethod.GET, "/v1/books/" + target + "/transactions", null))
        .at("/page/items/0");
  }

  private static byte[] sheetPaidWith(String payment) throws Exception {
    try (var workbook = new XSSFWorkbook();
        var out = new ByteArrayOutputStream()) {
      var sheet = workbook.createSheet("Transactions");
      var rows =
          List.of(
              List.of("Date", "Description", "Amount", "Type", "Category", "PaymentMethod"),
              List.of("2026-12-20", "Lunch", "-5.00", "Expense", "Food", payment));
      for (int r = 0; r < rows.size(); r++) {
        var row = sheet.createRow(r);
        for (int c = 0; c < rows.get(r).size(); c++) {
          row.createCell(c).setCellValue(rows.get(r).get(c));
        }
      }
      workbook.write(out);
      return out.toByteArray();
    }
  }

  private static String paymentCell(byte[] workbook) throws Exception {
    try (var book = new XSSFWorkbook(new ByteArrayInputStream(workbook))) {
      return book.getSheetAt(0).getRow(1).getCell(6).getStringCellValue();
    }
  }

  private byte[] download(HttpMethod method, String suffix, Object body) throws Exception {
    var builder = request(method, path(suffix)).with(jwt().jwt(j -> j.subject(me)));
    if (body != null) {
      builder.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
    }
    var result = mvc.perform(builder).andReturn();
    if (result.getRequest().isAsyncStarted()) {
      result = mvc.perform(asyncDispatch(result)).andReturn();
    }
    assertThat(result.getResponse().getStatus()).isEqualTo(200);
    return result.getResponse().getContentAsByteArray();
  }

  private static Map<String, Object> filter(String field, String operator, Object value) {
    var condition = new HashMap<String, Object>();
    condition.put("kind", "condition");
    condition.put("field", field);
    condition.put("operator", operator);
    if (value != null) condition.put("value", value);
    return Map.of("filter", condition);
  }

  private int count(String field, String operator, Object value) throws Exception {
    var response =
        call(HttpMethod.POST, path("/transactions/search"), filter(field, operator, value));
    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
    return body(response).get("totalCount").asInt();
  }

  private JsonNode transaction(Map<String, Object> payment) throws Exception {
    var response = save(payment);
    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
    return body(response);
  }

  private MockHttpServletResponse save(Map<String, Object> payment) throws Exception {
    return call(
        HttpMethod.POST,
        path("/transactions"),
        expense(category, payment),
        "Idempotency-Key",
        UUID.randomUUID().toString());
  }

  private static Map<String, Object> expense(String category, Map<String, Object> payment) {
    var payload = new HashMap<>(payment);
    payload.put("type", "EXPENSE");
    payload.put("amountMinor", 500);
    payload.put("occurredOn", "2026-12-20");
    payload.put("categoryId", category);
    return payload;
  }

  private JsonNode read(JsonNode tx) throws Exception {
    return body(call(HttpMethod.GET, path("/transactions/" + tx.get("id").asText()), null));
  }

  private JsonNode patch(JsonNode tx, Map<String, Object> changes) throws Exception {
    var response =
        call(
            HttpMethod.PATCH,
            path("/transactions/" + tx.get("id").asText()),
            changes,
            "If-Match",
            "\"" + read(tx).get("version").asText() + "\"");
    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
    return body(response);
  }

  private MockHttpServletResponse create(String name, String kind) throws Exception {
    return call(HttpMethod.POST, METHODS, Map.of("name", name, "kind", kind));
  }

  private JsonNode method(String name, String kind) throws Exception {
    var response = create(name, kind);
    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
    return body(response);
  }

  private MockHttpServletResponse edit(JsonNode method, Map<String, Object> changes)
      throws Exception {
    return call(
        HttpMethod.PATCH,
        METHODS + "/" + method.get("id").asText(),
        changes,
        "If-Match",
        "\"" + method.get("version").asText() + "\"");
  }

  private MockHttpServletResponse delete(JsonNode method, String version) throws Exception {
    return call(
        HttpMethod.DELETE, METHODS + "/" + method.get("id").asText(), null, "If-Match", version);
  }

  private List<String> names() throws Exception {
    return body(call(HttpMethod.GET, METHODS, null)).get("items").findValuesAsText("name");
  }

  private String createBook(String subject) throws Exception {
    return body(callAs(
            subject,
            HttpMethod.POST,
            "/v1/books",
            Map.of(
                "name", "Home",
                "currencyCode", "USD",
                "timezone", "America/New_York",
                "openingBalanceMinor", 0)))
        .get("id")
        .asText();
  }

  private String expenseCategory(String subject, String bookId) throws Exception {
    return body(callAs(
            subject,
            HttpMethod.POST,
            "/v1/books/" + bookId + "/categories",
            Map.of("type", "EXPENSE", "name", "Dining")))
        .get("id")
        .asText();
  }

  private String path(String suffix) {
    return "/v1/books/" + book + suffix;
  }

  private JsonNode body(MockHttpServletResponse response) throws Exception {
    return json.readTree(response.getContentAsString());
  }

  private MockHttpServletResponse call(
      HttpMethod method, String path, Object body, String... header) throws Exception {
    return callAs(me, method, path, body, header);
  }

  private MockHttpServletResponse callAs(
      String subject, HttpMethod method, String path, Object body, String... header)
      throws Exception {
    var builder = request(method, path).with(jwt().jwt(j -> j.subject(subject)));
    if (body != null) {
      builder.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
    }
    if (header.length == 2) builder.header(header[0], header[1]);
    return mvc.perform(builder).andReturn().getResponse();
  }
}
