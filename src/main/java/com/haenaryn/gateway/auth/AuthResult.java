package com.haenaryn.gateway.auth;

import lombok.Builder;
import lombok.Getter;
import org.springframework.http.HttpStatus;

import java.util.Map;

/**
 * {@link AuthProvider}의 인증 결과.
 */
@Getter
@Builder
public class AuthResult {

    private final boolean authenticated;
    private final HttpStatus errorStatus;
    private final Map<String, Object> attributes;

    public static AuthResult success(Map<String, Object> attributes) {
        return AuthResult.builder()
                .authenticated(true)
                .attributes(attributes)
                .build();
    }

    public static AuthResult failure(HttpStatus errorStatus) {
        return AuthResult.builder()
                .authenticated(false)
                .errorStatus(errorStatus)
                .build();
    }
}
