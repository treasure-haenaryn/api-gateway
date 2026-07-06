package com.haenaryn.gateway.controller;

import com.haenaryn.gateway.cache.CacheConfig;
import com.haenaryn.gateway.domain.route.RouteRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class FallbackControllerTest {

    private static final String DEFAULT_MESSAGE = "서비스가 일시적으로 사용할 수 없습니다.";

    private CacheManager cacheManager;
    private FallbackController controller;

    @BeforeEach
    void setUp() {
        CaffeineCacheManager manager = new CaffeineCacheManager();
        manager.setCacheNames(List.of(CacheConfig.ROUTE_CACHE));
        cacheManager = manager;
        controller = new FallbackController(cacheManager);
    }

    @Test
    @DisplayName("routeId 없이 /fallback으로 호출하면 기본 메시지를 반환한다")
    void noRouteIdReturnsDefaultMessage() {
        ResponseEntity<FallbackController.FallbackResponse> response = controller.fallbackDefault();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody().getMessage()).isEqualTo(DEFAULT_MESSAGE);
        assertThat(response.getBody().getRouteId()).isNull();
    }

    @Test
    @DisplayName("routeId가 캐시에 없으면 기본 메시지를 반환한다")
    void routeNotInCacheReturnsDefaultMessage() {
        ResponseEntity<FallbackController.FallbackResponse> response =
                controller.fallbackForRoute("unknown-route");

        assertThat(response.getBody().getMessage()).isEqualTo(DEFAULT_MESSAGE);
        assertThat(response.getBody().getRouteId()).isEqualTo("unknown-route");
    }

    @Test
    @DisplayName("캐시된 라우팅에 fallbackMessage가 없으면 기본 메시지를 반환한다")
    void routeWithoutFallbackMessageReturnsDefaultMessage() {
        Cache cache = cacheManager.getCache(CacheConfig.ROUTE_CACHE);
        cache.put("order-route", RouteRecord.builder()
                .routeId("order-route")
                .downstreamUri("http://localhost:1080")
                .isActive(true)
                .isDeleted(false)
                .build());

        ResponseEntity<FallbackController.FallbackResponse> response =
                controller.fallbackForRoute("order-route");

        assertThat(response.getBody().getMessage()).isEqualTo(DEFAULT_MESSAGE);
    }

    @Test
    @DisplayName("캐시된 라우팅에 fallbackMessage가 있으면 해당 메시지를 반환한다")
    void routeWithFallbackMessageReturnsCustomMessage() {
        Cache cache = cacheManager.getCache(CacheConfig.ROUTE_CACHE);
        cache.put("order-route", RouteRecord.builder()
                .routeId("order-route")
                .downstreamUri("http://localhost:1080")
                .isActive(true)
                .isDeleted(false)
                .fallbackMessage("주문 서비스 점검 중입니다.")
                .build());

        ResponseEntity<FallbackController.FallbackResponse> response =
                controller.fallbackForRoute("order-route");

        assertThat(response.getBody().getMessage()).isEqualTo("주문 서비스 점검 중입니다.");
        assertThat(response.getBody().getStatus()).isEqualTo("SERVICE_UNAVAILABLE");
    }
}
