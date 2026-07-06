package com.haenaryn.gateway.filter;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.List;

/**
 * 내부 전용 헤더(X-User-*, X-Internal-Token) 위조 시도를 감지해 로깅한다.
 * 실제 제거는 RouteLoader가 라우팅별로 부착하는 removeRequestHeader()가 담당한다 —
 * ServerRequest 레벨에서 만든 수정은 http() 프록시 호출에 반영되지 않기 때문이다.
 */
@Slf4j
@Component
@Order(1)
public class SecurityHeaderFilter implements HandlerFilterFunction<ServerResponse, ServerResponse> {

    private static final List<String> INTERNAL_HEADERS = List.of(
            "X-User-Id",
            "X-User-Role",
            "X-User-Email",
            "X-Internal-Token"
    );

    @Override
    public ServerResponse filter(ServerRequest request, HandlerFunction<ServerResponse> next)
            throws Exception {

        if (request.path().startsWith("/fallback") || request.path().startsWith("/actuator") || request.path().startsWith("/error")) {
            return next.handle(request);
        }

        INTERNAL_HEADERS.forEach(header -> {
            if (request.headers().firstHeader(header) != null) {
                log.warn("[SecurityHeaderFilter] 내부 헤더 위조 시도 감지 — header: {}, ip: {}",
                        header, request.remoteAddress().map(Object::toString).orElse("unknown"));
            }
        });

        return next.handle(request);
    }
}
