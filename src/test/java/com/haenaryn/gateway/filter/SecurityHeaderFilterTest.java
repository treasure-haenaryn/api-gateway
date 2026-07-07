package com.haenaryn.gateway.filter;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.List;

import static com.haenaryn.gateway.support.ServerRequestTestSupport.of;
import static com.haenaryn.gateway.support.ServerRequestTestSupport.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SecurityHeaderFilterTest {

    private final SecurityHeaderFilter filter = new SecurityHeaderFilter();

    private Logger logger;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void attachAppender() {
        logger = (Logger) LoggerFactory.getLogger(SecurityHeaderFilter.class);
        appender = new ListAppender<>();
        appender.setContext(logger.getLoggerContext());
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detachAppender() {
        logger.detachAppender(appender);
        appender.stop();
    }

    @SuppressWarnings("unchecked")
    private HandlerFunction<ServerResponse> okHandler() throws Exception {
        HandlerFunction<ServerResponse> next = mock(HandlerFunction.class);
        when(next.handle(any())).thenReturn(ServerResponse.ok().build());
        return next;
    }

    @Test
    @DisplayName("내부 전용 헤더(X-User-Id 등)가 오면 위조 시도로 감지해 경고 로그를 남기고, 요청은 그대로 다음 단계로 전달한다")
    void detectsForgedInternalHeadersButPassesRequestThrough() throws Exception {
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("X-User-Id", "spoofed-user");
        servletRequest.addHeader("X-User-Role", "ADMIN");
        servletRequest.addHeader("X-User-Email", "spoofed@evil.com");
        servletRequest.addHeader("X-Internal-Token", "leaked-token");
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        filter.filter(req, next);

        // 헤더 제거는 이제 이 클래스의 책임이 아니므로, next에는 원본 request가 그대로 전달된다
        verify(next).handle(req);

        List<String> messages = appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
        assertThat(messages).anyMatch(m -> m.contains("X-User-Id"));
        assertThat(messages).anyMatch(m -> m.contains("X-User-Role"));
        assertThat(messages).anyMatch(m -> m.contains("X-User-Email"));
        assertThat(messages).anyMatch(m -> m.contains("X-Internal-Token"));
    }

    @Test
    @DisplayName("위조 헤더가 없으면 경고 로그를 남기지 않는다")
    void noWarningWhenNoForgedHeaders() throws Exception {
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("X-Api-Version", "v1");
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        filter.filter(req, next);

        assertThat(appender.list).isEmpty();
    }

    @Test
    @DisplayName("/fallback 경로는 검증 없이 그대로 통과한다")
    void skipsFallbackPath() throws Exception {
        MockHttpServletRequest servletRequest = request("GET", "/fallback");
        servletRequest.addHeader("X-User-Id", "should-not-be-checked");
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        filter.filter(req, next);

        verify(next).handle(req);
        assertThat(appender.list).isEmpty();
    }

    @Test
    @DisplayName("/actuator 경로는 검증 없이 그대로 통과한다")
    void skipsActuatorPath() throws Exception {
        MockHttpServletRequest servletRequest = request("GET", "/actuator/health");
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        filter.filter(req, next);

        verify(next).handle(req);
    }
}
