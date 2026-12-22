package com.axel.pennywise.exception;

import com.axel.pennywise.util.RequestIdFilter;
import com.fasterxml.jackson.databind.exc.InvalidNullException;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.sql.SQLException;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

  private static final String UNIQUE_VIOLATION = "23505";
  private static final String UNSTORABLE_CHARACTER = "22021";

  @ExceptionHandler({
    CannotCreateTransactionException.class,
    DataAccessResourceFailureException.class
  })
  public ResponseEntity<ErrorResponse> handleDatabaseUnavailable(RuntimeException ex) {
    log.warn("Database connection unavailable");
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .header("Retry-After", "1")
        .body(error("DATABASE_UNAVAILABLE", "Database temporarily unavailable", List.of()));
  }

  @ExceptionHandler(OptimisticLockingFailureException.class)
  public ResponseEntity<ErrorResponse> handleConcurrentEdit(OptimisticLockingFailureException ex) {
    log.warn("Concurrent edit rejected: {}", ex.getMessage());
    return ResponseEntity.status(HttpStatus.PRECONDITION_FAILED)
        .body(error("ETAG_MISMATCH", "Resource was modified. Re-fetch and retry.", List.of()));
  }

  @ExceptionHandler(DataIntegrityViolationException.class)
  public ResponseEntity<ErrorResponse> handleDataIntegrity(
      DataIntegrityViolationException ex, HttpServletRequest request) {
    String sqlState =
        NestedExceptionUtils.getMostSpecificCause(ex) instanceof SQLException sql
            ? sql.getSQLState()
            : null;
    if (UNSTORABLE_CHARACTER.equals(sqlState)) {
      return ResponseEntity.badRequest()
          .body(error("VALIDATION_ERROR", "Text contains an unsupported character", List.of()));
    }
    if (!UNIQUE_VIOLATION.equals(sqlState)) return handleUnknown(ex, request);
    log.warn("Concurrent duplicate rejected: path={}", request.getRequestURI());
    return ResponseEntity.status(HttpStatus.CONFLICT)
        .body(error("CONFLICT", "Resource already exists", List.of()));
  }

  @ExceptionHandler(RateLimitExceededException.class)
  public ResponseEntity<ErrorResponse> handleRateLimit(RateLimitExceededException ex) {
    log.warn(
        "Rate limit exceeded: code={}, retryAfterSeconds={}", ex.code(), ex.retryAfterSeconds());
    return ResponseEntity.status(ex.status())
        .header("Retry-After", String.valueOf(ex.retryAfterSeconds()))
        .body(error(ex.code(), ex.getMessage(), ex.details()));
  }

  @ExceptionHandler(ApiException.class)
  public ResponseEntity<ErrorResponse> handleApi(ApiException ex) {
    log.warn("API error: code={}, message={}, status={}", ex.code(), ex.getMessage(), ex.status());
    return ResponseEntity.status(ex.status()).body(error(ex.code(), ex.getMessage(), ex.details()));
  }

  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException ex) {
    List<Map<String, Object>> details =
        ex.getBindingResult().getAllErrors().stream()
            .map(
                err -> {
                  Map<String, Object> m = new LinkedHashMap<>();
                  if (err instanceof FieldError fe) {
                    m.put("field", fe.getField());
                  }
                  m.put("message", err.getDefaultMessage());
                  return m;
                })
            .toList();

    log.warn("Validation error: error_count={}, errors={}", details.size(), details);
    return ResponseEntity.badRequest().body(error("VALIDATION_ERROR", "Invalid request", details));
  }

  @ExceptionHandler(ConstraintViolationException.class)
  public ResponseEntity<ErrorResponse> handleConstraint(ConstraintViolationException ex) {
    List<Map<String, Object>> details =
        ex.getConstraintViolations().stream()
            .map(
                v -> {
                  Map<String, Object> m = new LinkedHashMap<>();
                  m.put("path", v.getPropertyPath().toString());
                  m.put("message", v.getMessage());
                  return m;
                })
            .toList();

    log.warn("Constraint violation: violation_count={}, violations={}", details.size(), details);
    return ResponseEntity.badRequest().body(error("VALIDATION_ERROR", "Invalid request", details));
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  public ResponseEntity<ErrorResponse> handleBadJson(HttpMessageNotReadableException ex) {
    Throwable cause = ex.getCause();
    if (cause instanceof UnrecognizedPropertyException upe) {
      String field = upe.getPropertyName();
      log.warn("Rejected unknown request field: field={}", field);
      return ResponseEntity.badRequest()
          .body(
              error(
                  "VALIDATION_ERROR",
                  "Unknown field: " + field,
                  List.of(Map.of("field", field, "message", "Field is not writable"))));
    }
    if (cause instanceof InvalidNullException ine) {
      String field = ine.getPropertyName().getSimpleName();
      log.warn("Rejected explicit null for required field: field={}", field);
      return ResponseEntity.badRequest()
          .body(
              error(
                  "VALIDATION_ERROR",
                  "Field must not be null: " + field,
                  List.of(Map.of("field", field, "message", "must not be null"))));
    }
    log.warn("Malformed JSON request: message={}", ex.getMessage());
    return ResponseEntity.badRequest().body(error("BAD_REQUEST", "Malformed JSON", List.of()));
  }

  @ExceptionHandler(MethodArgumentTypeMismatchException.class)
  public ResponseEntity<ErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
    log.warn("Invalid request parameter: name={}, value={}", ex.getName(), ex.getValue());
    return ResponseEntity.badRequest()
        .body(
            error(
                "VALIDATION_ERROR",
                "Invalid value for request parameter: " + ex.getName(),
                List.of(
                    Map.of(
                        "parameter", ex.getName(),
                        "value", String.valueOf(ex.getValue())))));
  }

  @ExceptionHandler(MissingServletRequestParameterException.class)
  public ResponseEntity<ErrorResponse> handleMissingParameter(
      MissingServletRequestParameterException ex) {
    log.warn("Missing request parameter: name={}", ex.getParameterName());
    return ResponseEntity.badRequest()
        .body(
            error(
                "VALIDATION_ERROR",
                "Missing required request parameter: " + ex.getParameterName(),
                List.of(Map.of("parameter", ex.getParameterName()))));
  }

  @ExceptionHandler(DateTimeParseException.class)
  public ResponseEntity<ErrorResponse> handleDateTimeParse(DateTimeParseException ex) {
    log.warn("Invalid date request parameter: value={}", ex.getParsedString());
    return ResponseEntity.badRequest()
        .body(
            error(
                "VALIDATION_ERROR",
                "Invalid date format. Use YYYY-MM-DD",
                List.of(Map.of("value", ex.getParsedString()))));
  }

  @ExceptionHandler(MaxUploadSizeExceededException.class)
  public ResponseEntity<ErrorResponse> handleUploadTooLarge(MaxUploadSizeExceededException ex) {
    log.warn("Upload exceeds server limit: message={}", ex.getMessage());
    return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
        .body(error("FILE_TOO_LARGE", "Uploaded file exceeds the server's size limit", List.of()));
  }

  @ExceptionHandler(AccessDeniedException.class)
  public ResponseEntity<ErrorResponse> handleAccessDenied(AccessDeniedException ex) {
    log.warn("Access denied: message={}", ex.getMessage());
    return ResponseEntity.status(HttpStatus.FORBIDDEN)
        .body(
            error(
                "FORBIDDEN",
                "Authenticated user is not allowed to access this resource",
                List.of()));
  }

  /**
   * Routing failures are the client's mistake, not the server's: an unknown path, a wrong verb or
   * an unsupported media type carry their own 4xx status. Without this the catch-all below answered
   * them with a logged 500.
   */
  @ExceptionHandler({
    NoResourceFoundException.class,
    HttpRequestMethodNotSupportedException.class,
    HttpMediaTypeNotSupportedException.class,
    HttpMediaTypeNotAcceptableException.class
  })
  public ResponseEntity<ErrorResponse> handleRouting(Exception ex) {
    var routing = (org.springframework.web.ErrorResponse) ex;
    HttpStatus status = HttpStatus.valueOf(routing.getStatusCode().value());
    String code =
        switch (status) {
          case NOT_FOUND -> "NOT_FOUND";
          case METHOD_NOT_ALLOWED -> "METHOD_NOT_ALLOWED";
          case UNSUPPORTED_MEDIA_TYPE -> "UNSUPPORTED_MEDIA_TYPE";
          default -> "NOT_ACCEPTABLE";
        };
    log.warn("Unroutable request: status={}, message={}", status.value(), ex.getMessage());
    return ResponseEntity.status(status)
        .headers(routing.getHeaders())
        .body(error(code, status.getReasonPhrase(), List.of()));
  }

  @ExceptionHandler(Exception.class)
  public ResponseEntity<ErrorResponse> handleUnknown(Exception ex, HttpServletRequest request) {
    log.error(
        "Unexpected error in request: path={}, method={}",
        request.getRequestURI(),
        request.getMethod(),
        ex);
    return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .body(error("INTERNAL_ERROR", "Unexpected error", List.of()));
  }

  private ErrorResponse error(String code, String message, List<? extends Map<String, ?>> details) {
    String requestId = MDC.get(RequestIdFilter.MDC_KEY);
    return new ErrorResponse(
        new ErrorResponse.Error(code, message, details == null ? List.of() : details, requestId));
  }

  @ExceptionHandler(MissingRequestHeaderException.class)
  public ResponseEntity<ErrorResponse> handleMissingHeader(MissingRequestHeaderException ex) {
    String header = ex.getHeaderName();

    // Special-case If-Match to keep your existing error semantics
    String code = "MISSING_HEADER";
    String message = "Missing required header: " + header;

    if ("If-Match".equalsIgnoreCase(header)) {
      code = "MISSING_IF_MATCH";
      message = "If-Match header is required";
    } else if ("Idempotency-Key".equalsIgnoreCase(header)) {
      code = "MISSING_IDEMPOTENCY_KEY";
      message = "Idempotency-Key header is required";
    }

    return ResponseEntity.badRequest()
        .body(error(code, message, List.of(Map.of("header", header))));
  }
}
