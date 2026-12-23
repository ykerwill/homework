package com.abcbank.transaction.web.support;

import java.io.IOException;
import java.util.UUID;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class RequestIdFilter extends OncePerRequestFilter implements Ordered {

    static final String HEADER = "X-Request-Id";
    static final String KEY = "requestId";
    private static final int MAX_ID_LENGTH = 64;

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String requestId = validRequestId(request.getHeader(HEADER));
        if (requestId == null) {
            requestId = UUID.randomUUID().toString();
        }
        response.setHeader(HEADER, requestId);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");

        try (MDC.MDCCloseable ignored = MDC.putCloseable(KEY, requestId)) {
            chain.doFilter(request, response);
        } finally {
            MDC.remove("transactionId");
        }
    }

    private static String validRequestId(String candidate) {
        if (candidate == null) {
            return null;
        }
        String trimmed = candidate.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_ID_LENGTH) {
            return null;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c <= 0x20 || c >= 0x7f) {
                return null;
            }
        }
        return trimmed;
    }
}
