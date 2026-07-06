package com.haenaryn.gateway.integration;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.haenaryn.gateway.support.AbstractIntegrationTest;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 서킷브레이커 + 동적 폴백 메시지 HTTP 통합 테스트.
 */
class CircuitBreakerFallbackIntegrationTest extends AbstractIntegrationTest {

    private static final String ROUTE_ID = "it-circuit-breaker";
    private static final String FALLBACK_MESSAGE = "주문 서비스 점검 중입니다.";

    private static WireMockServer wireMockServer;

    @BeforeAll
    static void seedRoute() throws SQLException {
        wireMockServer = new WireMockServer(options().port(0));
        wireMockServer.start();

        runFlywayMigrations();
        upsertRoute(ROUTE_ID, "http://localhost:" + wireMockServer.port());
    }

    @AfterAll
    static void cleanUp() throws SQLException {
        wireMockServer.stop();
        deleteRoute(ROUTE_ID);
    }

    @DynamicPropertySource
    static void distinguishContext(DynamicPropertyRegistry registry) {
        registry.add("test.policy.marker", () -> "circuit-breaker");
        registry.add("gateway.rate-limit.ip-per-sec", () -> "10000");
    }

    @BeforeEach
    void resetWireMock() {
        wireMockServer.resetAll();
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
                INSERT INTO routes (route_id, downstream_uri, priority, auth_policy,
                                     circuit_breaker_config, fallback_message, is_active)
                VALUES (?, ?, 1, 'PUBLIC', '{"name":"testCB"}'::jsonb, ?, true)
                ON CONFLICT (route_id) DO UPDATE
                    SET downstream_uri = EXCLUDED.downstream_uri,
                        circuit_breaker_config = EXCLUDED.circuit_breaker_config,
                        fallback_message = EXCLUDED.fallback_message,
                        is_active = true
                """;
        try (Connection conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, routeId);
            ps.setString(2, downstreamUri);
            ps.setString(3, FALLBACK_MESSAGE);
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
    @DisplayName("다운스트림이 5xx를 반환하면 라우팅에 설정된 폴백 메시지로 응답한다")
    void singleFailureTriggersFallbackResponse() {
        wireMockServer.stubFor(get(urlPathEqualTo("/anything"))
                .willReturn(aResponse().withStatus(500)));

        ResponseEntity<String> response = restTemplate.getForEntity("/anything", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).contains(FALLBACK_MESSAGE);
    }

    @Test
    @DisplayName("연속 실패로 서킷브레이커가 OPEN되면 이후 요청은 다운스트림을 호출하지 않고 즉시 폴백된다")
    void repeatedFailuresOpenCircuitAndSkipDownstream() {
        wireMockServer.stubFor(get(urlPathEqualTo("/anything"))
                .willReturn(aResponse().withStatus(500)));

        for (int i = 0; i < 10; i++) {
            restTemplate.getForEntity("/anything", String.class);
        }

        int hitsBeforeExtra = wireMockServer.getAllServeEvents().size();

        for (int i = 0; i < 3; i++) {
            ResponseEntity<String> response = restTemplate.getForEntity("/anything", String.class);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        }

        int hitsAfterExtra = wireMockServer.getAllServeEvents().size();

        assertThat(hitsAfterExtra).isEqualTo(hitsBeforeExtra);
    }
}
