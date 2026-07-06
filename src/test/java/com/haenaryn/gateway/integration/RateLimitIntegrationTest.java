package com.haenaryn.gateway.integration;

import com.haenaryn.gateway.support.AbstractIntegrationTest;
import com.haenaryn.gateway.support.LocalEchoServer;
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

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Rate Limiting HTTP 통합 테스트.
 */
class RateLimitIntegrationTest extends AbstractIntegrationTest {

    private static final String ROUTE_ID = "it-rate-limit";
    private static final int IP_LIMIT_PER_SEC = 3;

    private static LocalEchoServer echoServer;

    @BeforeAll
    static void seedRoute() throws SQLException {
        echoServer = LocalEchoServer.start();
        runFlywayMigrations();
        upsertRoute(ROUTE_ID, echoServer.baseUrl());
    }

    @AfterAll
    static void cleanUp() throws SQLException {
        echoServer.close();
        deleteRoute(ROUTE_ID);
    }

    @DynamicPropertySource
    static void distinguishContext(DynamicPropertyRegistry registry) {
        registry.add("test.policy.marker", () -> "rate-limit");
        registry.add("gateway.rate-limit.ip-per-sec", () -> String.valueOf(IP_LIMIT_PER_SEC));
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
                VALUES (?, ?, 1, 'PUBLIC', true)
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

    private HttpEntity<Void> withVirtualIp(String virtualIp) {
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-Forwarded-For", virtualIp);
        return new HttpEntity<>(headers);
    }

    @Test
    @DisplayName("IP당 초당 제한 이내의 요청은 모두 통과한다")
    void requestsWithinLimitAllPass() {
        HttpEntity<Void> entity = withVirtualIp("10.10.10.1");
        for (int i = 0; i < IP_LIMIT_PER_SEC; i++) {
            ResponseEntity<String> response =
                    restTemplate.exchange("/anything", HttpMethod.GET, entity, String.class);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        }
    }

    @Test
    @DisplayName("IP당 초당 제한을 초과하면 429와 RateLimit 관련 헤더를 반환한다")
    void exceedingLimitReturns429WithHeaders() {
        HttpEntity<Void> entity = withVirtualIp("10.10.10.2");

        for (int i = 0; i < IP_LIMIT_PER_SEC; i++) {
            restTemplate.exchange("/anything", HttpMethod.GET, entity, String.class);
        }

        ResponseEntity<String> response =
                restTemplate.exchange("/anything", HttpMethod.GET, entity, String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(response.getHeaders().getFirst("X-RateLimit-Limit"))
                .isEqualTo(String.valueOf(IP_LIMIT_PER_SEC));
        assertThat(response.getHeaders().getFirst("X-RateLimit-Remaining")).isEqualTo("0");
        assertThat(response.getHeaders().getFirst("Retry-After")).isNotNull();
        assertThat(response.getHeaders().getFirst("X-RateLimit-Reset")).isNotNull();
    }

    @Test
    @DisplayName("/fallback, /actuator 경로는 Rate Limit 검증 없이 항상 통과한다")
    void infraPathsSkipRateLimit() {
        HttpEntity<Void> entity = withVirtualIp("10.10.10.3");
        for (int i = 0; i < IP_LIMIT_PER_SEC + 5; i++) {
            ResponseEntity<String> response =
                    restTemplate.exchange("/actuator/health", HttpMethod.GET, entity, String.class);
            assertThat(response.getStatusCode()).isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        }
    }
}
