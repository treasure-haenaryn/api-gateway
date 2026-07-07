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
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Retry retries 기본값 통합 테스트.
 *
 * gatewayRouterFunction은 모든 라우팅이 RequestPredicates.all()로 매칭되어 경로 구분이 없으므로
 * (API Gateway 테스트 코드 정리_V2.md "정책별 HTTP 통합 테스트 설계 명시" 참고),
 * 이 클래스는 다른 통합 테스트와 마찬가지로 라우팅을 단 1개만 심어 독립된 컨텍스트에서 검증한다.
 */
class RetryDefaultIntegrationTest extends AbstractIntegrationTest {

    private static final String ROUTE_ID = "it-retry-default";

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
        registry.add("test.policy.marker", () -> "retry-default");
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
        // retry_config에 retries 키를 아예 넣지 않아 RouteLoader.applyRetry()의 기본값(2)이 적용되는지 검증
        String sql = """
                INSERT INTO routes (route_id, downstream_uri, priority, auth_policy, retry_config, is_active)
                VALUES (?, ?, 1, 'PUBLIC', '{}'::jsonb, true)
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
    @DisplayName("retry_config에 retries 값이 없으면 기본값 2로 적용된다 (최초 1회 + 재시도 2회 = 총 3회)")
    void appliesDefaultRetriesWhenNotConfigured() {
        String path = "/retry-default";

        wireMockServer.stubFor(get(urlPathEqualTo(path))
                .willReturn(aResponse().withStatus(500)));

        ResponseEntity<String> response = restTemplate.getForEntity(path, String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        wireMockServer.verify(3, getRequestedFor(urlPathEqualTo(path)));
    }
}
