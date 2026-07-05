package com.haenaryn.gateway.integration;

import com.haenaryn.gateway.support.AbstractIntegrationTest;
import com.haenaryn.gateway.support.LocalEchoServer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PUBLIC 정책 라우팅 HTTP 통합 테스트.
 *
 * <p>{@code gatewayRouterFunction} 빈은 Spring 컨텍스트 기동 시 한 번만 조립되므로,
 * 이 라우팅은 반드시 컨텍스트가 뜨기 전(Flyway 마이그레이션 직후)에 DB에 심어야 한다.
 * Postgres/Redis 컨테이너는 다른 정책 통합 테스트 클래스와 공유되므로(Singleton 패턴),
 * {@link #distinguishContext} 로 별도 컨텍스트를 강제하는 것과 별개로, 다른 클래스의
 * 라우팅 데이터가 남아있으면 predicate가 전부 동일(RequestPredicates.all())해서 서로 경합한다.
 * 그래서 {@link #cleanUpRoute()}에서 이 클래스가 심은 라우팅을 반드시 지운다.</p>
 */
class PublicPolicyIntegrationTest extends AbstractIntegrationTest {

    private static final String ROUTE_ID = "it-policy-public";
    private static LocalEchoServer echoServer;

    @BeforeAll
    static void seedPublicRoute() throws SQLException {
        echoServer = LocalEchoServer.start();
        runFlywayMigrations();
        upsertRoute(ROUTE_ID, echoServer.baseUrl(), "PUBLIC");
    }

    @AfterAll
    static void cleanUp() throws SQLException {
        echoServer.close();
        deleteRoute(ROUTE_ID);
    }

    @DynamicPropertySource
    static void distinguishContext(DynamicPropertyRegistry registry) {
        registry.add("test.policy.marker", () -> "public");
        // 다른 정책 통합 테스트와 Redis IP 카운터를 공유하므로 넉넉하게 완화 (Rate Limit 자체는 RateLimitFilterTest에서 별도 검증)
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

    private static void upsertRoute(String routeId, String downstreamUri, String authPolicy) throws SQLException {
        String sql = """
                INSERT INTO routes (route_id, downstream_uri, priority, auth_policy, is_active)
                VALUES (?, ?, 1, ?, true)
                ON CONFLICT (route_id) DO UPDATE
                    SET downstream_uri = EXCLUDED.downstream_uri,
                        auth_policy = EXCLUDED.auth_policy,
                        is_active = true
                """;
        try (Connection conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, routeId);
            ps.setString(2, downstreamUri);
            ps.setString(3, authPolicy);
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
    @DisplayName("PUBLIC 정책 라우팅은 아무 인증 헤더 없이도 다운스트림까지 프록시된다")
    void publicRouteRequiresNoAuthentication() {
        ResponseEntity<String> response = restTemplate.getForEntity("/anything", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }
}
