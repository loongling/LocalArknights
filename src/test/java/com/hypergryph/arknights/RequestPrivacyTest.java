package com.hypergryph.arknights;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

import javax.servlet.http.HttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class RequestPrivacyTest {
    @Test
    void interceptorOnlyReadsTheRouteTemplateAndVerb() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn("POST");
        when(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE))
                .thenReturn("/example/{id}");
        new HttpRequestLoggerInterceptor().afterCompletion(
                request, new MockHttpServletResponse(), new Object(), null);
        verify(request).getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        verify(request).getMethod();
        verifyNoMoreInteractions(request);
    }

    @Test
    void internalErrorsDoNotReturnExceptionMessages() {
        var response = new MockHttpServletResponse();
        var result = new GlobalExceptionHandler().handleAny(
                new MockHttpServletRequest("POST", "/example"),
                response, new IllegalArgumentException("synthetic-private-detail"));
        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(result.getIntValue("statusCode")).isEqualTo(500);
        assertThat(result.toJSONString()).doesNotContain("synthetic-private-detail");
    }
}
