package com.axel.pennywise.security.ratelimit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.servlet.DispatcherType;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

class RateLimitInterceptorCostTest {

  private static final RateLimitProperties PROPERTIES =
      new RateLimitProperties(
          true,
          new RateLimitProperties.Bucket(60, 2),
          new RateLimitProperties.Ip(8, 0.1),
          new RateLimitProperties.Global(200, 50),
          new RateLimitProperties.Costs(1, 2, 2, 3, 5, 20, 25, 40, 1));

  private final RateLimitInterceptor interceptor = new RateLimitInterceptor(PROPERTIES, null);

  @Test
  void costsFollowTheWorkEachEndpointDoes() {
    String tx = "/v1/books/{bookId}/transactions";
    assertEquals(40, interceptor.cost("POST", tx + "/import"));
    assertEquals(25, interceptor.cost("GET", tx + "/export"));
    assertEquals(25, interceptor.cost("POST", tx + "/export/query"));
    assertEquals(5, interceptor.cost("GET", "/v1/books/{bookId}/summary/range"));
    assertEquals(3, interceptor.cost("POST", tx + "/search"));
    assertEquals(2, interceptor.cost("GET", "/v1/books"));
    assertEquals(2, interceptor.cost("GET", tx));
    assertEquals(1, interceptor.cost("GET", tx + "/{txId}"));
    assertEquals(2, interceptor.cost("POST", tx));
    assertEquals(2, interceptor.cost("DELETE", tx + "/{txId}"));
    assertEquals(1, interceptor.cost("POST", "/v1/auth/login"));
  }

  @Test
  void streamingContinuationIsNotChargedAgain() {
    var request = new MockHttpServletRequest("GET", "/v1/books/b/transactions/export");
    request.setAttribute(
        HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/v1/books/{bookId}/transactions/export");
    request.setDispatcherType(DispatcherType.ASYNC);
    var store = mock(PostgresTokenBucket.class);
    when(store.tryConsume(anyString(), anyDouble(), anyDouble(), anyDouble())).thenReturn(9);

    assertTrue(
        new RateLimitInterceptor(PROPERTIES, store)
            .preHandle(request, new MockHttpServletResponse(), new Object()));

    verifyNoInteractions(store);
  }
}
