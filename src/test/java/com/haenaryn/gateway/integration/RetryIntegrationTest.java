package com.haenaryn.gateway.integration;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.haenaryn.gateway.support.AbstractIntegrationTest;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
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
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Retry 통합 테스트.
 */
class RetryIntegrationTest extends AbstractIntegrationTest {

    private static final String ROUTE_ID = "it-retry";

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
        registry.add("test.policy.marker", () -> "retry");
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
                INSERT INTO routes (route_id, downstream_uri, priority, auth_policy, retry_config, is_active)
                VALUES (?, ?, 1, 'PUBLIC', '{"retries":3}'::jsonb, true)
                ON CONFLICT (route_id) DO UPDATE
                    SET downstream_uri = EXCLUDED.downstream_uri,
                        retry_config = EXCLUDED.retry_config,
                        is_active = true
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
    @DisplayName("다운스트림이 일시적으로 5xx를 반환하다 성공하면 재시도로 최종 성공한다")
    void retriesUntilDownstreamSucceeds() {
        String path = "/retry-success";

        wireMockServer.stubFor(get(urlPathEqualTo(path))
                .inScenario("retry-success-scenario")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(500))
                .willSetStateTo("first-failure-done"));

        wireMockServer.stubFor(get(urlPathEqualTo(path))
                .inScenario("retry-success-scenario")
                .whenScenarioStateIs("first-failure-done")
                .willReturn(aResponse().withStatus(500))
                .willSetStateTo("second-failure-done"));

        wireMockServer.stubFor(get(urlPathEqualTo(path))
                .inScenario("retry-success-scenario")
                .whenScenarioStateIs("second-failure-done")
                .willReturn(aResponse().withStatus(200).withBody("{\"status\":\"ok\"}")));

        ResponseEntity<String> response = restTemplate.getForEntity(path, String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        wireMockServer.verify(3, getRequestedFor(urlPathEqualTo(path)));
    }

    @Test
    @DisplayName("재시도 횟수를 모두 소진해도 계속 실패하면 마지막 실패 응답을 그대로 반환한다")
    void returnsLastFailureWhenRetriesExhausted() {
        String path = "/retry-exhausted";

        wireMockServer.stubFor(get(urlPathEqualTo(path))
                .willReturn(aResponse().withStatus(500)));

        ResponseEntity<String> response = restTemplate.getForEntity(path, String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        // 최초 1회 + 재시도 3회 = 총 4회
        wireMockServer.verify(4, getRequestedFor(urlPathEqualTo(path)));
    }

    @Test
    @DisplayName("GET이 아닌 메서드는 실패해도 재시도되지 않는다")
    void nonGetMethodIsNotRetried() {
        String path = "/retry-post-only";

        wireMockServer.stubFor(post(urlPathEqualTo(path))
                .willReturn(aResponse().withStatus(500)));

        ResponseEntity<String> response =
                restTemplate.exchange(path, HttpMethod.POST, HttpEntity.EMPTY, String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        wireMockServer.verify(1, postRequestedFor(urlPathEqualTo(path)));
    }
}
