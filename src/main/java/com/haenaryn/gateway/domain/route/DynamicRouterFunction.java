package com.haenaryn.gateway.domain.route;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 내부 위임 대상을 원자적으로 교체할 수 있는 RouterFunction.
 *
 * Spring 빈 자체는 애플리케이션 기동 시 한 번만 생성되어 RouterFunctionMapping에
 * 등록되지만, replace()로 내부 위임 대상만 바꾸면 라우팅 추가/삭제나 라우팅별 설정 변경을
 * 재시작 없이 반영할 수 있다. RouteLoader가 캐시를 갱신할 때마다 이 클래스를 통해
 * 라우터를 재조립한다.
 */
@Component
public class DynamicRouterFunction implements RouterFunction<ServerResponse> {

    private static final RouterFunction<ServerResponse> EMPTY = request -> Optional.empty();

    private final AtomicReference<RouterFunction<ServerResponse>> delegate =
            new AtomicReference<>(EMPTY);

    public void replace(RouterFunction<ServerResponse> newRouterFunction) {
        delegate.set(newRouterFunction != null ? newRouterFunction : EMPTY);
    }

    @Override
    public Optional<HandlerFunction<ServerResponse>> route(ServerRequest request) {
        return delegate.get().route(request);
    }
}
