package com.haenaryn.gateway.integration;

import com.haenaryn.gateway.support.AbstractIntegrationTest;
import com.haenaryn.gateway.support.LocalEchoServer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Prometheus 커스텀 메트릭 HTTP 통합 테스트.
 */
class PrometheusMetricsIntegrationTest extends AbstractIntegrationTest {

    private static final String ROUTE_ID = "it-metrics";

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
        registry.add("test.policy.marker", () -> "metrics");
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
    @DisplayName("요청 처리 후 /actuator/prometheus에 route_id 태그가 채워진 커스텀 메트릭이 노출된다")
    void customRouteMetricIsExposedWithCorrectRouteIdTag() {
        ResponseEntity<String> proxied = restTemplate.getForEntity("/anything", String.class);
        assertThat(proxied.getStatusCode().is2xxSuccessful()).isTrue();

        ResponseEntity<String> metrics = restTemplate.getForEntity("/actuator/prometheus", String.class);

        assertThat(metrics.getStatusCode().is2xxSuccessful()).isTrue();
        String body = metrics.getBody();
        assertThat(body).contains("gateway_route_duration_seconds");
        assertThat(body).contains("route_id=\"" + ROUTE_ID + "\"");
        assertThat(body).doesNotContain("route_id=\"unknown\"");
    }
}
