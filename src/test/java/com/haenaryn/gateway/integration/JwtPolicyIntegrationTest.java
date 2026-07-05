package com.haenaryn.gateway.integration;

import com.haenaryn.gateway.support.AbstractIntegrationTest;
import com.haenaryn.gateway.support.LocalEchoServer;
import com.haenaryn.gateway.support.LocalJwksServer;
import com.haenaryn.gateway.support.TestJwtIssuer;
import com.nimbusds.jose.jwk.JWKSet;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.security.KeyPair;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Date;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * JWT 정책 라우팅 HTTP 통합 테스트.
 *
 * <p>JWT만으로(X-API-Key 없이) 실제 HTTP 요청이 다운스트림까지 도달하는지 확인한다.</p>
 */
class JwtPolicyIntegrationTest extends AbstractIntegrationTest {

    private static final String ROUTE_ID = "it-policy-jwt";
    private static final String KID = "it-policy-jwt-kid";

    private static LocalEchoServer echoServer;
    private static LocalJwksServer jwksServer;
    private static KeyPair keyPair;

    @BeforeAll
    static void seedJwtRoute() throws SQLException {
        echoServer = LocalEchoServer.start();

        keyPair = TestJwtIssuer.generateEcKeyPair();
        JWKSet jwkSet = LocalJwksServer.toJwkSet(TestJwtIssuer.publicKey(keyPair), KID);
        jwksServer = LocalJwksServer.start(jwkSet);

        runFlywayMigrations();
        upsertRoute(ROUTE_ID, echoServer.baseUrl());
    }

    @AfterAll
    static void cleanUp() throws SQLException {
        echoServer.close();
        jwksServer.close();
        deleteRoute(ROUTE_ID);
    }

    @DynamicPropertySource
    static void distinguishContext(DynamicPropertyRegistry registry) {
        registry.add("test.policy.marker", () -> "jwt");
        registry.add("gateway.jwt.jwks-uri", () -> jwksServer.jwksUri());
        // 다른 정책 통합 테스트와 Redis IP 카운터를 공유하므로 원래값보다 크게 설정
        registry.add("gateway.rate-limit.ip-per-sec", () -> "10000");
    }

    private static void runFlywayMigrations() {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .load()
                .migrate();
    }

    private static void upsertRoute(String routeId, String downstreamUri) throws SQLException {
        String sql = """
                INSERT INTO routes (route_id, downstream_uri, priority, auth_policy, is_active)
                VALUES (?, ?, 1, 'JWT', true)
                ON CONFLICT (route_id) DO UPDATE
                    SET downstream_uri = EXCLUDED.downstream_uri, is_active = true
                """;
        try (Connection conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, routeId);
            ps.setString(2, downstreamUri);
            ps.executeUpdate();
        }
    }

    private static void deleteRoute(String routeId) throws SQLException {
        try (Connection conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             PreparedStatement ps = conn.prepareStatement("DELETE FROM routes WHERE route_id = ?")) {
            ps.setString(1, routeId);
            ps.executeUpdate();
        }
    }

    private String validToken() {
        return TestJwtIssuer.issue(TestJwtIssuer.privateKey(keyPair), KID, "it-user", "USER", "it-user@test.com",
                new Date(System.currentTimeMillis() + 60_000), UUID.randomUUID().toString());
    }

    @Test
    @DisplayName("JWT 정책 라우팅에 Authorization 헤더 없이 요청하면 401을 반환한다")
    void missingAuthorizationReturns401() {
        ResponseEntity<String> response = restTemplate.getForEntity("/anything", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("JWT 정책 라우팅에 X-API-Key만 들고 요청해도 401을 반환한다 (JWT 정책은 API Key를 인정하지 않음)")
    void apiKeyHeaderAloneIsNotAcceptedByJwtPolicy() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-API-Key", "irrelevant-key");
        HttpEntity<Void> entity = new HttpEntity<>(headers);

        ResponseEntity<String> response =
                restTemplate.exchange("/anything", HttpMethod.GET, entity, String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("유효한 JWT로 요청하면 JWT 정책 라우팅이 실제로 다운스트림까지 프록시된다 (Phase 8에서 막혔던 시나리오)")
    void validJwtPassesThroughToDownstream() {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(validToken());
        HttpEntity<Void> entity = new HttpEntity<>(headers);

        ResponseEntity<String> response =
                restTemplate.exchange("/anything", HttpMethod.GET, entity, String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("만료된 JWT로 요청하면 401을 반환한다")
    void expiredJwtReturns401() {
        String expired = TestJwtIssuer.issue(TestJwtIssuer.privateKey(keyPair), KID, "it-user", "USER",
                "it-user@test.com", new Date(System.currentTimeMillis() - 60_000), UUID.randomUUID().toString());
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(expired);
        HttpEntity<Void> entity = new HttpEntity<>(headers);

        ResponseEntity<String> response =
                restTemplate.exchange("/anything", HttpMethod.GET, entity, String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}
