package com.haenaryn.gateway.domain.route;

/**
 * 라우팅별 인증 정책.
 */
public enum AuthPolicy {

    // 인증 없이 통과
    PUBLIC,

    // X-API-Key 헤더 검증
    API_KEY,

    // Authorization: Bearer JWT 검증
    JWT
}
