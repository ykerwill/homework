package com.abcbank.transaction.web.support;

import java.util.concurrent.TimeUnit;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/** 只记路由模板，避免在访问日志里留下账号和交易 ID。 */
public final class AccessLogInterceptor implements HandlerInterceptor {

    private static final Logger LOG = LoggerFactory.getLogger(AccessLogInterceptor.class);
    private static final String START = AccessLogInterceptor.class.getName() + ".start";

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (handler instanceof HandlerMethod && LOG.isDebugEnabled()) {
            request.setAttribute(START, System.nanoTime());
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler,
                                Exception failure) {
        Long start = (Long) request.getAttribute(START);
        if (start == null) {
            return;
        }
        request.removeAttribute(START);
        HandlerMethod method = (HandlerMethod) handler;
        int status = response.getStatus();
        if (failure != null && status < 400) {
            status = HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
        }
        long duration = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        LOG.debug("method={} route={} status={} durationMs={} operation={}.{}",
                request.getMethod(), request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE),
                status, duration, method.getBeanType().getSimpleName(), method.getMethod().getName());
    }
}
