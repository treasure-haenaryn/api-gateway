package com.haenaryn.gateway.filter;

import com.haenaryn.gateway.config.RateLimitConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.List;

import static com.haenaryn.gateway.support.ServerRequestTestSupport.of;
import static com.haenaryn.gateway.support.ServerRequestTestSupport.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RateLimitFilterTest {

    private static final int IP_PER_SEC = 30;
    private static final int APIKEY_PER_SEC = 100;
    private static final int APIKEY_PER_DAY = 10_000;

    // 토큰 버킷 스크립트는 성공 시 남은 토큰 수(0 이상), 거부 시 -1을 반환한다
    private static final long REJECTED = -1L;
    private static final long ALLOWED = 1L;

    private StringRedisTemplate redisTemplate;
    private RateLimitFilter filter;

    @BeforeEach
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);

        RateLimitConfig config = new RateLimitConfig();
        ReflectionTestUtils.setField(config, "ipPerSec", IP_PER_SEC);
        ReflectionTestUtils.setField(config, "apikeyPerSec", APIKEY_PER_SEC);
        ReflectionTestUtils.setField(config, "apikeyPerDay", APIKEY_PER_DAY);

        filter = new RateLimitFilter(redisTemplate, config);
    }

    @SuppressWarnings("unchecked")
    private void stubExecuteReturns(Long... valuesInOrder) {
        when(redisTemplate.execute(any(RedisScript.class), anyList(), any(), any(), any()))
                .thenReturn(valuesInOrder[0],
                        java.util.Arrays.copyOfRange(valuesInOrder, 1, valuesInOrder.length));
    }

    @SuppressWarnings("unchecked")
    private HandlerFunction<ServerResponse> okHandler() throws Exception {
        HandlerFunction<ServerResponse> next = mock(HandlerFunction.class);
        when(next.handle(any())).thenReturn(ServerResponse.ok().build());
        return next;
    }

    @Test
    @DisplayName("IP 초당 제한을 초과하면 429와 RateLimit 헤더를 반환한다")
    void ipLimitExceededReturns429() throws Exception {
        stubExecuteReturns(REJECTED);
        ServerRequest req = of(request("GET", "/api/orders"));
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = filter.filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(429);
        assertThat(response.headers().getFirst("X-RateLimit-Limit")).isEqualTo(String.valueOf(IP_PER_SEC));
        assertThat(response.headers().getFirst("Retry-After")).isNotNull();
        verify(next, never()).handle(any());
    }

    @Test
    @DisplayName("API Key 초당 제한을 초과하면 429를 반환한다 (IP 제한은 통과)")
    void apiKeyPerSecLimitExceededReturns429() throws Exception {
        stubExecuteReturns(ALLOWED, REJECTED);
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.setAttribute("apiKeyPrefix", "gw_sk_te");
        servletRequest.setAttribute("apiKeyId", 1L);
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = filter.filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(429);
        assertThat(response.headers().getFirst("X-RateLimit-Limit")).isEqualTo(String.valueOf(APIKEY_PER_SEC));
    }

    @Test
    @DisplayName("API Key 일별 제한을 초과하면 429를 반환한다 (초당 제한은 통과)")
    void apiKeyPerDayLimitExceededReturns429() throws Exception {
        stubExecuteReturns(ALLOWED, ALLOWED, REJECTED);
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.setAttribute("apiKeyPrefix", "gw_sk_te");
        servletRequest.setAttribute("apiKeyId", 1L);
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = filter.filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(429);
        assertThat(response.headers().getFirst("X-RateLimit-Limit")).isEqualTo(String.valueOf(APIKEY_PER_DAY));
    }

    @Test
    @DisplayName("모든 제한 이내이면 다운스트림으로 통과한다")
    void withinAllLimitsPasses() throws Exception {
        stubExecuteReturns(ALLOWED, ALLOWED, ALLOWED);
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.setAttribute("apiKeyPrefix", "gw_sk_te");
        servletRequest.setAttribute("apiKeyId", 1L);
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = filter.filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(200);
    }

    @Test
    @DisplayName("Redis 장애 시 fail-open 정책으로 통과한다")
    void redisFailureFailsOpen() throws Exception {
        when(redisTemplate.execute(any(RedisScript.class), anyList(), any(), any(), any()))
                .thenThrow(new RuntimeException("Redis connection refused"));
        ServerRequest req = of(request("GET", "/api/orders"));
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = filter.filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(200);
    }

    @Test
    @DisplayName("/fallback, /actuator 경로는 Rate Limit 검증 없이 통과한다")
    void skipsFallbackAndActuatorPaths() throws Exception {
        for (String path : List.of("/fallback", "/actuator/health")) {
            ServerRequest req = of(request("GET", path));
            HandlerFunction<ServerResponse> next = okHandler();

            ServerResponse response = filter.filter(req, next);

            assertThat(response.statusCode().value()).isEqualTo(200);
        }
        verify(redisTemplate, never()).execute(any(RedisScript.class), anyList(), any(), any(), any());
    }

    @Test
    @DisplayName("X-Forwarded-For 헤더가 있으면 원격 주소 대신 사용한다")
    void usesForwardedForHeaderWhenPresent() throws Exception {
        stubExecuteReturns(ALLOWED);
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("X-Forwarded-For", "203.0.113.5, 10.0.0.1");
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        filter.filter(req, next);

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<List<String>> keysCaptor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(redisTemplate).execute(any(RedisScript.class), keysCaptor.capture(), any(), any(), any());
        assertThat(keysCaptor.getValue().get(0)).contains("203.0.113.5");
    }
}
