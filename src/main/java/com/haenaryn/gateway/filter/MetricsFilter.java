package com.haenaryn.gateway.filter;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.concurrent.TimeUnit;

/**
 * 라우팅별 요청 소요 시간 기록.
 *
 * <p>이전에는 전역 필터로 등록되어 요청 속성(routeId)을 읽어 라우팅을 식별했으나,
 * .before() 단계가 ServerRequest를 새 인스턴스로 복사(ServerRequest.from(request).build())하며
 * 진행되는 구조상, 전역 필터가 들고 있는 request 참조와 라우팅별 필터 체인 안쪽에서 속성이
 * 채워진 request가 서로 다른 객체가 되어 속성이 보이지 않는 문제가 있었다.</p>
 *
 * <p>RouteLoader.buildSingleRoute()가 이미 routeId를 알고 있으므로, 요청 속성을 거치지 않고
 * {@link #forRoute(String)}로 라우팅별 인스턴스를 만들어 라우팅 자체에 부착한다
 * (AuthFilter.forPolicy()와 동일한 패턴).</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MetricsFilter {

    private final MeterRegistry meterRegistry;

    public HandlerFilterFunction<ServerResponse, ServerResponse> forRoute(String routeId) {
        return (request, next) -> handle(routeId, request, next);
    }

    private ServerResponse handle(String routeId, ServerRequest request, HandlerFunction<ServerResponse> next)
            throws Exception {

        long startTime = System.currentTimeMillis();

        try {
            ServerResponse response = next.handle(request);
            long duration = System.currentTimeMillis() - startTime;
            recordRouteDuration(routeId, String.valueOf(response.statusCode().value()), duration);
            return response;

        } catch (Exception e) {
            long duration = System.currentTimeMillis() - startTime;
            recordRouteDuration(routeId, "500", duration);
            throw e;
        }
    }

    // 라우팅별 요청 소요 시간 기록
    // → Grafana에서 라우팅별 응답 시간, 상태 코드별 분포 확인 가능
    private void recordRouteDuration(String routeId, String status, long durationMs) {
        Timer.builder("gateway.route.duration")
                .description("라우팅별 요청 소요 시간")
                .tag("route_id", routeId)
                .tag("status", status)
                .register(meterRegistry)
                .record(durationMs, TimeUnit.MILLISECONDS);
    }
}
