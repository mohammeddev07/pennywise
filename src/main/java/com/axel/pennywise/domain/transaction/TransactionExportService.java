package com.axel.pennywise.domain.transaction;

import com.axel.pennywise.domain.common.MoneyLimits;
import com.axel.pennywise.exception.ApiException;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Writes transactions to the standard "Transactions" .xlsx layout via POI's streaming writer. */
@Service
public class TransactionExportService {

  private static final String[] HEADERS = {
    "Date",
    "Time",
    "Description",
    "Amount",
    "Type",
    "Category",
    "PaymentMethod",
    "Notes",
    "Currency",
    "ExternalId"
  };

  /**
   * @param currencyCode the book's currency, resolved by the caller before streaming starts. Must
   *     not be read off {@code tx.getBook()} here - this runs inside the StreamingResponseBody
   *     callback, after the controller method has returned and the request's Hibernate session has
   *     closed, so any lazy association access throws LazyInitializationException.
   */
  public void writeXlsx(
      Iterable<TransactionEntity> transactions,
      String currencyCode,
      ZoneId zone,
      OutputStream out) {
    try (SXSSFWorkbook workbook = new SXSSFWorkbook(100)) {
      Sheet sheet = workbook.createSheet("Transactions");

      CellStyle dateStyle = workbook.createCellStyle();
      dateStyle.setDataFormat(workbook.createDataFormat().getFormat("yyyy-mm-dd"));
      CellStyle timeStyle = workbook.createCellStyle();
      timeStyle.setDataFormat(workbook.createDataFormat().getFormat("hh:mm"));
      // Minor units scale by the book currency's digits (JPY has none), never a fixed 2.
      int digits = MoneyLimits.minorUnitDigits(currencyCode);
      CellStyle amountStyle = workbook.createCellStyle();
      amountStyle.setDataFormat(
          workbook.createDataFormat().getFormat(digits == 0 ? "0" : "0." + "0".repeat(digits)));

      Row header = sheet.createRow(0);
      for (int i = 0; i < HEADERS.length; i++) {
        header.createCell(i).setCellValue(HEADERS[i]);
      }

      int rowNum = 1;
      for (TransactionEntity tx : transactions) {
        writeRow(
            sheet.createRow(rowNum++),
            tx,
            currencyCode,
            zone,
            digits,
            dateStyle,
            timeStyle,
            amountStyle);
      }

      workbook.write(out);
    } catch (IOException e) {
      throw new ApiException(
          HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Failed to write export file");
    }
  }

  private void writeRow(
      Row row,
      TransactionEntity tx,
      String currencyCode,
      ZoneId zone,
      int digits,
      CellStyle dateStyle,
      CellStyle timeStyle,
      CellStyle amountStyle) {
    Cell dateCell = row.createCell(0);
    dateCell.setCellValue(tx.getOccurredOn());
    dateCell.setCellStyle(dateStyle);

    LocalDateTime occurredAt = localTimeOnLedgerDate(tx, zone);
    if (occurredAt != null) {
      Cell timeCell = row.createCell(1);
      timeCell.setCellValue(occurredAt.toLocalTime().toSecondOfDay() / 86400.0);
      timeCell.setCellStyle(timeStyle);
    }

    row.createCell(2).setCellValue(tx.getTitle() == null ? "" : tx.getTitle());

    BigDecimal minor = BigDecimal.valueOf(tx.getAmountMinor(), digits);
    BigDecimal signedAmount = tx.getType() == TransactionType.EXPENSE ? minor.negate() : minor;
    Cell amountCell = row.createCell(3);
    amountCell.setCellValue(signedAmount.setScale(digits, RoundingMode.UNNECESSARY).doubleValue());
    amountCell.setCellStyle(amountStyle);

    row.createCell(4).setCellValue(tx.getType() == TransactionType.EXPENSE ? "Expense" : "Income");
    row.createCell(5).setCellValue(tx.getCategory().getName());
    row.createCell(6).setCellValue(paymentMethodLabel(tx));
    row.createCell(7).setCellValue(tx.getNote() == null ? "" : tx.getNote());
    row.createCell(8).setCellValue(currencyCode);
    row.createCell(9)
        .setCellValue(tx.getExternalId() != null ? tx.getExternalId() : tx.getId().toString());
  }

  private static String paymentMethodLabel(TransactionEntity tx) {
    if (tx.getCustomPaymentMethod() != null) return tx.getCustomPaymentMethod().getName();
    return tx.getPaymentMethod() == null ? "" : tx.getPaymentMethod().name();
  }

  private static LocalDateTime localTimeOnLedgerDate(TransactionEntity tx, ZoneId zone) {
    if (tx.getOccurredAt() == null) return null;
    LocalDateTime local = tx.getOccurredAt().atZoneSameInstant(zone).toLocalDateTime();
    return local.toLocalDate().equals(tx.getOccurredOn()) ? local : null;
  }
}
