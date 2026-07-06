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
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 내부 전용 헤더(X-User-Id 등) 위조 방어 HTTP 통합 테스트.
 */
class InternalHeaderForgeryIntegrationTest extends AbstractIntegrationTest {

    private static final String ROUTE_ID = "it-header-forgery";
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
        registry.add("test.policy.marker", () -> "header-forgery");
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

    @Test
    @DisplayName("위조된 내부 헤더(X-User-Id 등)는 다운스트림에 전달되기 전 제거된다")
    void internalHeadersAreStrippedBeforeReachingDownstream() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-User-Id", "spoofed-admin");
        headers.add("X-User-Role", "ADMIN");
        headers.add("X-User-Email", "spoofed@evil.com");
        headers.add("X-Internal-Token", "leaked-secret");
        headers.add("X-Api-Version", "v1");
        HttpEntity<Void> entity = new HttpEntity<>(headers);

        ResponseEntity<String> response =
                restTemplate.exchange("/anything", HttpMethod.GET, entity, String.class);

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();

        Map<String, String> received = echoServer.lastRequestHeaders();
        assertThat(received).doesNotContainKey("X-User-Id");
        assertThat(received).doesNotContainKey("X-User-Role");
        assertThat(received).doesNotContainKey("X-User-Email");
        assertThat(received).doesNotContainKey("X-Internal-Token");
        assertThat(received).containsEntry("X-Api-Version", "v1");
    }
}
