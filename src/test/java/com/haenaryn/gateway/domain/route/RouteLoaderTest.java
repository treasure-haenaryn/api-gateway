package com.haenaryn.gateway.domain.route;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.haenaryn.gateway.auth.AuthFilter;
import com.haenaryn.gateway.cache.CacheConfig;
import com.haenaryn.gateway.filter.ApiKeyScopeFilter;
import com.haenaryn.gateway.filter.MetricsFilter;
import com.haenaryn.gateway.filter.RateLimitFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RouteLoaderTest {

    private RouteRepository routeRepository;
    private CacheManager cacheManager;
    private AuthFilter authFilter;
    private ApiKeyScopeFilter apiKeyScopeFilter;
    private RateLimitFilter rateLimitFilter;
    private MetricsFilter metricsFilter;
    private DynamicRouterFunction dynamicRouterFunction;
    private RouteLoader routeLoader;

    @BeforeEach
    void setUp() {
        routeRepository = mock(RouteRepository.class);
        CaffeineCacheManager manager = new CaffeineCacheManager();
        manager.setCacheNames(List.of(CacheConfig.ROUTE_CACHE));
        cacheManager = manager;

        authFilter = mock(AuthFilter.class);
        apiKeyScopeFilter = mock(ApiKeyScopeFilter.class);
        rateLimitFilter = mock(RateLimitFilter.class);
        metricsFilter = mock(MetricsFilter.class);
        dynamicRouterFunction = mock(DynamicRouterFunction.class);

        // buildSingleRoute()가 builder.filter(authFilter.forPolicy(...)) /
        // builder.filter(metricsFilter.forRoute(...))를 호출하므로
        // 통과용 HandlerFilterFunction을 반환하도록 스텁
        HandlerFilterFunction<ServerResponse, ServerResponse> passThrough =
                (request, next) -> next.handle(request);
        when(authFilter.forPolicy(any())).thenReturn(passThrough);
        when(metricsFilter.forRoute(any())).thenReturn(passThrough);

        routeLoader = new RouteLoader(routeRepository, cacheManager, new ObjectMapper(),
                authFilter, apiKeyScopeFilter, rateLimitFilter, metricsFilter, dynamicRouterFunction);
    }

    private RouteRecord.RouteRecordBuilder baseRoute(String routeId, int priority) {
        return RouteRecord.builder()
                .id(1L)
                .routeId(routeId)
                .downstreamUri("http://localhost:1080")
                .priority(priority)
                .authPolicy(AuthPolicy.API_KEY)
                .isActive(true)
                .isDeleted(false);
    }

    @Test
    @DisplayName("loadRoutes 호출 시 활성 라우팅이 캐시에 반영된다")
    void loadRoutesPopulatesCache() {
        when(routeRepository.findAllActive()).thenReturn(List.of(
                baseRoute("route-a", 1).build(),
                baseRoute("route-b", 2).build()
        ));

        routeLoader.loadRoutes();

        Cache cache = cacheManager.getCache(CacheConfig.ROUTE_CACHE);
        assertThat(cache.get("route-a", RouteRecord.class)).isNotNull();
        assertThat(cache.get("route-b", RouteRecord.class)).isNotNull();
    }

    @Test
    @DisplayName("캐시에 반영된 라우팅은 authPolicy 값을 그대로 보존한다")
    void loadRoutesPreservesAuthPolicy() {
        when(routeRepository.findAllActive()).thenReturn(List.of(
                baseRoute("route-public", 1).authPolicy(AuthPolicy.PUBLIC).build(),
                baseRoute("route-jwt", 2).authPolicy(AuthPolicy.JWT).build()
        ));

        routeLoader.loadRoutes();

        Cache cache = cacheManager.getCache(CacheConfig.ROUTE_CACHE);
        assertThat(cache.get("route-public", RouteRecord.class).getAuthPolicy())
                .isEqualTo(AuthPolicy.PUBLIC);
        assertThat(cache.get("route-jwt", RouteRecord.class).getAuthPolicy())
                .isEqualTo(AuthPolicy.JWT);
    }

    @Test
    @DisplayName("loadRoutes 재실행 시 더 이상 존재하지 않는 라우팅은 캐시에서 제거된다")
    void loadRoutesEvictsStaleEntries() {
        when(routeRepository.findAllActive()).thenReturn(List.of(baseRoute("route-a", 1).build()));
        routeLoader.loadRoutes();

        Cache cache = cacheManager.getCache(CacheConfig.ROUTE_CACHE);
        assertThat(cache.get("route-a", RouteRecord.class)).isNotNull();

        // route-a가 삭제되고 route-b만 남은 상황을 재현
        when(routeRepository.findAllActive()).thenReturn(List.of(baseRoute("route-b", 1).build()));
        routeLoader.loadRoutes();

        assertThat(cache.get("route-a", RouteRecord.class)).isNull();
        assertThat(cache.get("route-b", RouteRecord.class)).isNotNull();
    }

    @Test
    @DisplayName("refreshRoute: DB에서 활성 상태로 조회되면 캐시가 갱신된다")
    void refreshRouteUpdatesActiveRoute() {
        when(routeRepository.findByRouteId("route-a"))
                .thenReturn(Optional.of(baseRoute("route-a", 5).build()));

        routeLoader.refreshRoute("route-a");

        Cache cache = cacheManager.getCache(CacheConfig.ROUTE_CACHE);
        RouteRecord cached = cache.get("route-a", RouteRecord.class);
        assertThat(cached).isNotNull();
        assertThat(cached.getPriority()).isEqualTo(5);
    }

    @Test
    @DisplayName("refreshRoute: DB에서 비활성 상태로 조회되면 캐시에서 제거된다")
    void refreshRouteEvictsInactiveRoute() {
        when(routeRepository.findAllActive()).thenReturn(List.of(baseRoute("route-a", 1).build()));
        routeLoader.loadRoutes();

        when(routeRepository.findByRouteId("route-a"))
                .thenReturn(Optional.of(baseRoute("route-a", 1).isActive(false).build()));
        routeLoader.refreshRoute("route-a");

        Cache cache = cacheManager.getCache(CacheConfig.ROUTE_CACHE);
        assertThat(cache.get("route-a", RouteRecord.class)).isNull();
    }

    @Test
    @DisplayName("refreshRoute: DB에 아예 없으면 캐시에서 제거된다")
    void refreshRouteEvictsWhenNotFoundInDb() {
        when(routeRepository.findAllActive()).thenReturn(List.of(baseRoute("route-a", 1).build()));
        routeLoader.loadRoutes();

        when(routeRepository.findByRouteId("route-a")).thenReturn(Optional.empty());
        routeLoader.refreshRoute("route-a");

        Cache cache = cacheManager.getCache(CacheConfig.ROUTE_CACHE);
        assertThat(cache.get("route-a", RouteRecord.class)).isNull();
    }

    @Test
    @DisplayName("활성 라우팅이 없으면 buildRouterFunction은 null을 반환한다")
    void buildRouterFunctionReturnsNullWhenEmpty() {
        RouterFunction<ServerResponse> result = routeLoader.buildRouterFunction();
        assertThat(result).isNull();
    }

    @Test
    @DisplayName("활성 라우팅이 있으면 buildRouterFunction은 RouterFunction을 반환한다")
    void buildRouterFunctionReturnsFunctionWhenRoutesExist() {
        when(routeRepository.findAllActive()).thenReturn(List.of(baseRoute("route-a", 1).build()));
        routeLoader.loadRoutes();

        RouterFunction<ServerResponse> result = routeLoader.buildRouterFunction();

        assertThat(result).isNotNull();
    }

    @Test
    @DisplayName("loadRoutes는 각 라우팅의 authPolicy에 맞는 AuthFilter를 부착해 라우터를 재조립한다")
    void loadRoutesAttachesAuthFilterPerPolicy() {
        when(routeRepository.findAllActive()).thenReturn(List.of(
                baseRoute("route-public", 1).authPolicy(AuthPolicy.PUBLIC).build(),
                baseRoute("route-jwt", 2).authPolicy(AuthPolicy.JWT).build()
        ));

        routeLoader.loadRoutes();

        verify(authFilter, times(1)).forPolicy(AuthPolicy.PUBLIC);
        verify(authFilter, times(1)).forPolicy(AuthPolicy.JWT);
    }

    @Test
    @DisplayName("loadRoutes는 각 라우팅의 routeId로 MetricsFilter를 부착해 라우터를 재조립한다")
    void loadRoutesAttachesMetricsFilterPerRoute() {
        when(routeRepository.findAllActive()).thenReturn(List.of(
                baseRoute("route-a", 1).build(),
                baseRoute("route-b", 2).build()
        ));

        routeLoader.loadRoutes();

        verify(metricsFilter, times(1)).forRoute("route-a");
        verify(metricsFilter, times(1)).forRoute("route-b");
    }

    @Test
    @DisplayName("loadRoutes 호출 시 DynamicRouterFunction의 위임 대상이 교체된다")
    void loadRoutesReplacesDynamicRouterFunction() {
        when(routeRepository.findAllActive()).thenReturn(List.of(baseRoute("route-a", 1).build()));

        routeLoader.loadRoutes();

        verify(dynamicRouterFunction, times(1)).replace(any());
    }

    @Test
    @DisplayName("refreshRoute 호출 시에도 DynamicRouterFunction의 위임 대상이 교체된다")
    void refreshRouteReplacesDynamicRouterFunction() {
        when(routeRepository.findByRouteId("route-a"))
                .thenReturn(Optional.of(baseRoute("route-a", 1).build()));

        routeLoader.refreshRoute("route-a");

        verify(dynamicRouterFunction, times(1)).replace(any());
    }
}
