package com.haenaryn.gateway.filter;

import com.haenaryn.gateway.cache.CacheConfig;
import com.haenaryn.gateway.domain.apikey.ApiKeyScopeRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCacheManager;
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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ApiKeyScopeFilterTest {

    private CacheManager cacheManager;
    private ApiKeyScopeFilter filter;

    @BeforeEach
    void setUp() {
        CaffeineCacheManager manager = new CaffeineCacheManager();
        manager.setCacheNames(List.of(CacheConfig.API_SCOPE_CACHE));
        cacheManager = manager;
        filter = new ApiKeyScopeFilter(cacheManager);
    }

    private void putScopes(Long apiKeyId, List<ApiKeyScopeRecord> scopes) {
        Cache cache = cacheManager.getCache(CacheConfig.API_SCOPE_CACHE);
        cache.put(apiKeyId, scopes);
    }

    @SuppressWarnings("unchecked")
    private HandlerFunction<ServerResponse> okHandler() throws Exception {
        HandlerFunction<ServerResponse> next = mock(HandlerFunction.class);
        when(next.handle(any())).thenReturn(ServerResponse.ok().build());
        return next;
    }

    @Test
    @DisplayName("apiKeyId 속성이 없으면(=JWT 등 다른 인증) 스코프 검증을 스킵한다")
    void skipsWhenNoApiKeyId() throws Exception {
        ServerRequest req = of(request("GET", "/api/orders"));
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = filter.filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(200);
    }

    @Test
    @DisplayName("스코프가 없는 API Key는 403을 반환한다")
    void noScopesReturns403() throws Exception {
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.setAttribute("apiKeyId", 1L);
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = filter.filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(403);
        verify(next, never()).handle(any());
    }

    @Test
    @DisplayName("경로/메서드가 스코프와 일치하지 않으면 403을 반환한다")
    void pathOrMethodMismatchReturns403() throws Exception {
        putScopes(1L, List.of(
                ApiKeyScopeRecord.builder()
                        .id(1L).apiKeyId(1L)
                        .pathPattern("/api/orders/**")
                        .allowedMethods(List.of("GET"))
                        .isActive(true)
                        .build()
        ));
        MockHttpServletRequest servletRequest = request("POST", "/api/orders/1");
        servletRequest.setAttribute("apiKeyId", 1L);
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = filter.filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(403);
    }

    @Test
    @DisplayName("경로/메서드가 스코프와 일치하면 통과한다")
    void matchingScopePasses() throws Exception {
        putScopes(1L, List.of(
                ApiKeyScopeRecord.builder()
                        .id(1L).apiKeyId(1L)
                        .pathPattern("/api/orders/**")
                        .allowedMethods(List.of("GET", "POST"))
                        .isActive(true)
                        .build()
        ));
        MockHttpServletRequest servletRequest = request("POST", "/api/orders/1");
        servletRequest.setAttribute("apiKeyId", 1L);
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = filter.filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(200);
    }

    @Test
    @DisplayName("스코프 캐시 자체를 찾을 수 없으면 403을 반환한다")
    void scopeCacheMissingReturns403() throws Exception {
        // apiScopeCache를 등록하지 않은 CacheManager → getCache가 null을 반환하는 상황 재현
        CaffeineCacheManager brokenManager = new CaffeineCacheManager();
        brokenManager.setCacheNames(List.of("unrelatedCache"));
        ApiKeyScopeFilter brokenFilter = new ApiKeyScopeFilter(brokenManager);

        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.setAttribute("apiKeyId", 1L);
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = brokenFilter.filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(403);
        verify(next, never()).handle(any());
    }

    @Test
    @DisplayName("/fallback, /actuator 경로는 스코프 검증 없이 통과한다")
    void skipsFallbackAndActuatorPaths() throws Exception {
        for (String path : List.of("/fallback", "/actuator/health")) {
            MockHttpServletRequest servletRequest = request("GET", path);
            servletRequest.setAttribute("apiKeyId", 1L); // 스코프 캐시에 없어도 스킵되어야 함
            ServerRequest req = of(servletRequest);
            HandlerFunction<ServerResponse> next = okHandler();

            ServerResponse response = filter.filter(req, next);

            assertThat(response.statusCode().value()).isEqualTo(200);
        }
    }
}
