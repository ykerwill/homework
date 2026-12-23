package com.abcbank.transaction.web.support;

import jakarta.servlet.ServletException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RequestIdFilterTest {

    @Test
    void exposesTheSameRequestIdToTheResponseAndLogs() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        new RequestIdFilter().doFilter(request, response, (incoming, outgoing) -> {
            String requestId = response.getHeader(RequestIdFilter.HEADER);
            assertNotNull(requestId);
            assertEquals(requestId, MDC.get(RequestIdFilter.KEY));
        });

        assertNull(MDC.get(RequestIdFilter.KEY));
    }

    @Test
    void keepsOnlyTheCurrentRequestIdAndPreservesUnrelatedMdcFields() throws Exception {
        RequestIdFilter filter = new RequestIdFilter();
        try (MDC.MDCCloseable ignored = MDC.putCloseable("other", "keep")) {
            for (String id : new String[] {"request-1", "request-2"}) {
                MockHttpServletRequest request = new MockHttpServletRequest();
                request.addHeader(RequestIdFilter.HEADER, id);
                MockHttpServletResponse response = new MockHttpServletResponse();
                filter.doFilter(request, response, (incoming, outgoing) -> assertEquals(id, MDC.get(RequestIdFilter.KEY)));
                assertEquals(id, response.getHeader(RequestIdFilter.HEADER));
                assertNull(MDC.get(RequestIdFilter.KEY));
                assertEquals("keep", MDC.get("other"));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"invalid\nid", "   ", "请求编号", "12345678901234567890123456789012345678901234567890123456789012345"})
    void rejectsTheInvalidHeaderAndClearsContextWhenTheRequestFails(String invalidId) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(RequestIdFilter.HEADER, invalidId);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThrows(ServletException.class, () -> new RequestIdFilter().doFilter(request, response, (incoming, outgoing) -> {
            String requestId = response.getHeader(RequestIdFilter.HEADER);
            assertNotNull(requestId);
            assertNotEquals(invalidId, requestId);
            assertEquals(requestId, MDC.get(RequestIdFilter.KEY));
            MDC.put("transactionId", "TX-42");
            throw new ServletException("synthetic failure");
        }));

        assertNull(MDC.get(RequestIdFilter.KEY));
        assertNull(MDC.get("transactionId"));
    }
}
