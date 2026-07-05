package com.haenaryn.gateway.filter;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import static com.haenaryn.gateway.support.ServerRequestTestSupport.of;
import static com.haenaryn.gateway.support.ServerRequestTestSupport.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SecurityHeaderFilterTest {

    private final SecurityHeaderFilter filter = new SecurityHeaderFilter();

    @Test
    @DisplayName("내부 전용 헤더(X-User-Id 등)는 다운스트림으로 전달되기 전에 제거된다")
    void removesInternalHeadersBeforeForwarding() throws Exception {
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("X-User-Id", "spoofed-user");
        servletRequest.addHeader("X-User-Role", "ADMIN");
        servletRequest.addHeader("X-User-Email", "spoofed@evil.com");
        servletRequest.addHeader("X-Internal-Token", "leaked-token");
        servletRequest.addHeader("X-Api-Version", "v1"); // 일반 헤더는 유지되어야 함
        ServerRequest req = of(servletRequest);

        @SuppressWarnings("unchecked")
        HandlerFunction<ServerResponse> next = mock(HandlerFunction.class);
        when(next.handle(any())).thenReturn(ServerResponse.ok().build());

        filter.filter(req, next);

        org.mockito.ArgumentCaptor<ServerRequest> captor =
                org.mockito.ArgumentCaptor.forClass(ServerRequest.class);
        verify(next).handle(captor.capture());

        ServerRequest sanitized = captor.getValue();
        assertThat(sanitized.headers().firstHeader("X-User-Id")).isNull();
        assertThat(sanitized.headers().firstHeader("X-User-Role")).isNull();
        assertThat(sanitized.headers().firstHeader("X-User-Email")).isNull();
        assertThat(sanitized.headers().firstHeader("X-Internal-Token")).isNull();
        assertThat(sanitized.headers().firstHeader("X-Api-Version")).isEqualTo("v1");
    }

    @Test
    @DisplayName("/fallback 경로는 헤더 제거 없이 그대로 통과한다")
    void skipsFallbackPath() throws Exception {
        MockHttpServletRequest servletRequest = request("GET", "/fallback");
        servletRequest.addHeader("X-User-Id", "should-remain");
        ServerRequest req = of(servletRequest);

        @SuppressWarnings("unchecked")
        HandlerFunction<ServerResponse> next = mock(HandlerFunction.class);
        when(next.handle(any())).thenReturn(ServerResponse.ok().build());

        filter.filter(req, next);

        verify(next).handle(req);
    }

    @Test
    @DisplayName("/actuator 경로는 헤더 제거 없이 그대로 통과한다")
    void skipsActuatorPath() throws Exception {
        MockHttpServletRequest servletRequest = request("GET", "/actuator/health");
        ServerRequest req = of(servletRequest);

        @SuppressWarnings("unchecked")
        HandlerFunction<ServerResponse> next = mock(HandlerFunction.class);
        when(next.handle(any())).thenReturn(ServerResponse.ok().build());

        filter.filter(req, next);

        verify(next).handle(req);
    }
}
