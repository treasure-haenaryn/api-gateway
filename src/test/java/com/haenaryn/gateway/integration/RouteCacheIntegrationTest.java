package com.haenaryn.gateway.integration;

import com.haenaryn.gateway.cache.CacheConfig;
import com.haenaryn.gateway.domain.route.RouteLoader;
import com.haenaryn.gateway.domain.route.RouteRecord;
import com.haenaryn.gateway.pubsub.CacheEventPublisher;
import com.haenaryn.gateway.support.AbstractIntegrationTest;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 라우팅 DB → 캐시 동기화 및 Redis Pub/Sub 라우팅 갱신 통합 테스트.
 */
class RouteCacheIntegrationTest extends AbstractIntegrationTest {

    private static final String ROUTE_PREFIX = "it-route-";

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private RouteLoader routeLoader;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private CacheEventPublisher cacheEventPublisher;

    @AfterEach
    void cleanUpTestRoutes() {
        jdbcClient.sql("DELETE FROM routes WHERE route_id LIKE :prefix")
                .param("prefix", ROUTE_PREFIX + "%")
                .update();
    }

    private void insertRoute(String routeId, String downstreamUri, int priority, boolean isActive) {
        jdbcClient.sql("""
                        INSERT INTO routes (route_id, downstream_uri, priority, is_active)
                        VALUES (:routeId, :downstreamUri, :priority, :isActive)
                        """)
                .param("routeId", routeId)
                .param("downstreamUri", downstreamUri)
                .param("priority", priority)
                .param("isActive", isActive)
                .update();
    }

    private Cache routeCache() {
        return cacheManager.getCache(CacheConfig.ROUTE_CACHE);
    }

    @Test
    @DisplayName("DB에 라우팅을 insert하고 loadRoutes()를 호출하면 캐시에 반영된다")
    void insertedRouteIsReflectedAfterLoadRoutes() {
        String routeId = ROUTE_PREFIX + "sync-1";
        insertRoute(routeId, "http://localhost:1080", 1, true);

        routeLoader.loadRoutes();

        RouteRecord cached = routeCache().get(routeId, RouteRecord.class);
        assertThat(cached).isNotNull();
        assertThat(cached.getDownstreamUri()).isEqualTo("http://localhost:1080");
        assertThat(cached.isActive()).isTrue();
    }

    @Test
    @DisplayName("insert된 라우팅은 auth_policy 기본값(API_KEY)이 캐시에도 반영된다")
    void insertedRouteHasDefaultAuthPolicy() {
        String routeId = ROUTE_PREFIX + "authpolicy-1";
        insertRoute(routeId, "http://localhost:1080", 1, true);

        routeLoader.loadRoutes();

        RouteRecord cached = routeCache().get(routeId, RouteRecord.class);
        assertThat(cached.getAuthPolicy().name()).isEqualTo("API_KEY");
    }

    @Test
    @DisplayName("loadRoutes() 재호출 시 DB에서 삭제(soft delete)된 라우팅은 캐시에서 제거된다")
    void softDeletedRouteIsEvictedAfterReload() {
        String routeId = ROUTE_PREFIX + "sync-2";
        insertRoute(routeId, "http://localhost:1080", 1, true);
        routeLoader.loadRoutes();
        assertThat(routeCache().get(routeId, RouteRecord.class)).isNotNull();

        jdbcClient.sql("UPDATE routes SET is_deleted = true WHERE route_id = :routeId")
                .param("routeId", routeId)
                .update();

        routeLoader.loadRoutes();

        assertThat(routeCache().get(routeId, RouteRecord.class)).isNull();
    }

    @Test
    @DisplayName("Redis Pub/Sub으로 라우팅 변경 이벤트를 발행하면 캐시가 비동기로 갱신된다")
    void publishingRouteUpdatedEventRefreshesCacheAsynchronously() {
        String routeId = ROUTE_PREFIX + "pubsub-1";
        insertRoute(routeId, "http://localhost:1080", 1, true);
        routeLoader.loadRoutes();

        jdbcClient.sql("UPDATE routes SET downstream_uri = :uri WHERE route_id = :routeId")
                .param("uri", "http://localhost:1081")
                .param("routeId", routeId)
                .update();

        cacheEventPublisher.publishRouteUpdated(routeId);

        Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> {
                    RouteRecord cached = routeCache().get(routeId, RouteRecord.class);
                    assertThat(cached).isNotNull();
                    assertThat(cached.getDownstreamUri()).isEqualTo("http://localhost:1081");
                });
    }

    @Test
    @DisplayName("비활성으로 갱신된 라우팅은 Pub/Sub 이벤트 처리 후 캐시에서 제거된다")
    void deactivatingRouteEvictsFromCacheViaPubSub() {
        String routeId = ROUTE_PREFIX + "pubsub-2";
        insertRoute(routeId, "http://localhost:1080", 1, true);
        routeLoader.loadRoutes();
        assertThat(routeCache().get(routeId, RouteRecord.class)).isNotNull();

        jdbcClient.sql("UPDATE routes SET is_active = false WHERE route_id = :routeId")
                .param("routeId", routeId)
                .update();

        cacheEventPublisher.publishRouteUpdated(routeId);

        Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .untilAsserted(() ->
                        assertThat(routeCache().get(routeId, RouteRecord.class)).isNull());
    }
}
