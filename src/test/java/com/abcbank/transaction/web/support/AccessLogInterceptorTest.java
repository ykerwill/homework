package com.abcbank.transaction.web.support;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.abcbank.transaction.service.AccountService;
import com.abcbank.transaction.web.controller.AccountController;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class AccessLogInterceptorTest {

    @ParameterizedTest
    @CsvSource({"200,false,200", "200,true,500", "503,true,503"})
    void logsFinalStatusWithoutAccountNumberOrCredentials(int status, boolean failed, int expected) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/accounts/123456789/balance");
        request.addHeader("X-Private", "private-header");
        request.setQueryString("note=private-note");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/accounts/{accountNo}/balance");
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(status);
        Exception failure = failed ? new IllegalStateException("private-detail") : null;
        HandlerMethod handler = new HandlerMethod(new AccountController(mock(AccountService.class)),
                "getBalance", String.class);

        Logger logger = (Logger) LoggerFactory.getLogger(AccessLogInterceptor.class);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        Level previous = logger.getLevel();
        try {
            AccessLogInterceptor interceptor = new AccessLogInterceptor();
            logger.setLevel(Level.INFO);
            interceptor.preHandle(request, response, handler);
            interceptor.afterCompletion(request, response, handler, failure);
            assertThat(logs.list).isEmpty();

            logger.setLevel(Level.DEBUG);
            interceptor.preHandle(request, response, handler);
            interceptor.afterCompletion(request, response, handler, failure);
        } finally {
            logger.setLevel(previous);
            logger.detachAppender(logs);
            logs.stop();
        }

        assertThat(logs.list).hasSize(1);
        assertThat(logs.list.get(0).getFormattedMessage())
                .contains("route=/api/v1/accounts/{accountNo}/balance", "status=" + expected)
                .doesNotContain("123456789", "private-header", "private-note", "private-detail");
    }
}
