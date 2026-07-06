package com.haenaryn.gateway.support;

import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.function.ServerRequest;

import java.util.List;

/**
 * 필터 단위 테스트에서 실제 {@link ServerRequest} 인스턴스를 만들기 위한 헬퍼.
 */
public final class ServerRequestTestSupport {

    private ServerRequestTestSupport() {
    }

    public static ServerRequest of(MockHttpServletRequest servletRequest) {
        return ServerRequest.create(servletRequest, List.of());
    }

    public static MockHttpServletRequest request(String method, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setRemoteAddr("127.0.0.1");
        return request;
    }
}
