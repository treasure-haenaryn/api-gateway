package com.haenaryn.gateway.auth;

import org.springframework.web.servlet.function.ServerRequest;

/**
 * 인증 방식을 추상화하는 인터페이스.
 */
public interface AuthProvider {

    AuthResult authenticate(ServerRequest request);
}
