package com.haenaryn.gateway.config;

import com.haenaryn.gateway.domain.route.DynamicRouterFunction;
import com.haenaryn.gateway.domain.route.RouteLoader;
import com.haenaryn.gateway.filter.LoggingFilter;
import com.haenaryn.gateway.filter.SecurityHeaderFilter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

@Slf4j
@Configuration
@RequiredArgsConstructor
public class GatewayRouterConfig {

    private final RouteLoader routeLoader;
    private final DynamicRouterFunction dynamicRouterFunction;
    private final LoggingFilter loggingFilter;
    private final SecurityHeaderFilter securityHeaderFilter;

    @Bean
    public RouterFunction<ServerResponse> gatewayRouterFunction() {
        routeLoader.loadRoutes();

        // 전역 필터 체인 등록 (인증/스코프/Rate Limit/메트릭은 라우팅별로 RouteLoader에서 부착됨)
        // .filter() 체이닝은 역순 실행
        RouterFunction<ServerResponse> filtered = dynamicRouterFunction
                .filter(securityHeaderFilter)
                .filter(loggingFilter);

        log.info("[GatewayRouterConfig] RouterFunction 등록 완료");
        return filtered;
    }
}
