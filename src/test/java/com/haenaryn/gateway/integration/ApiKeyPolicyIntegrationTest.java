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
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * API_KEY 정책 라우팅 HTTP 통합 테스트.
 *
 * <p>{@code gatewayRouterFunction}과 API Key/스코프 캐시 모두 컨텍스트 기동 시(ApplicationRunner)
 * DB를 읽어 채워지므로, 라우팅과 API Key/스코프 데이터를 전부 컨텍스트가 뜨기 전에 심어야 한다.</p>
 */
class ApiKeyPolicyIntegrationTest extends AbstractIntegrationTest {

    private static final String ROUTE_ID = "it-policy-apikey";
    private static final String RAW_KEY = "it-policy-apikey-secret";
    private static LocalEchoServer echoServer;

    @BeforeAll
    static void seedApiKeyRoute() throws SQLException {
        echoServer = LocalEchoServer.start();
        runFlywayMigrations();

        try (Connection conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            upsertRoute(conn, ROUTE_ID, echoServer.baseUrl());
            long apiKeyId = upsertApiKey(conn, RAW_KEY);
            upsertScope(conn, apiKeyId);
        }
    }

    @AfterAll
    static void cleanUp() throws SQLException {
        echoServer.close();
        deleteRoute(ROUTE_ID);
    }

    @DynamicPropertySource
    static void distinguishContext(DynamicPropertyRegistry registry) {
        registry.add("test.policy.marker", () -> "apikey");
        // 다른 정책 통합 테스트와 Redis IP 카운터를 공유하므로 원래값보다 크게 설정 (Rate Limit 자체는 RateLimitFilterTest에서 별도 검증)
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

    private static void upsertRoute(Connection conn, String routeId, String downstreamUri) throws SQLException {
        String sql = """
                INSERT INTO routes (route_id, downstream_uri, priority, auth_policy, is_active)
                VALUES (?, ?, 1, 'API_KEY', true)
                ON CONFLICT (route_id) DO UPDATE
                    SET downstream_uri = EXCLUDED.downstream_uri, is_active = true
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, routeId);
            ps.setString(2, downstreamUri);
            ps.executeUpdate();
        }
    }

    private static long upsertApiKey(Connection conn, String rawKey) throws SQLException {
        String hash = sha256(rawKey);
        String sql = """
                INSERT INTO api_keys (key_prefix, key_hash, name, key_type, is_active)
                VALUES (?, ?, 'it-policy-key', 'EXTERNAL', true)
                ON CONFLICT (key_hash) DO UPDATE SET is_active = true
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, "it_pk");
            ps.setString(2, hash);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = conn.prepareStatement("SELECT id FROM api_keys WHERE key_hash = ?")) {
            ps.setString(1, hash);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong("id");
            }
        }
    }

    private static void upsertScope(Connection conn, long apiKeyId) throws SQLException {
        try (PreparedStatement check = conn.prepareStatement(
                "SELECT 1 FROM api_key_scopes WHERE api_key_id = ?")) {
            check.setLong(1, apiKeyId);
            try (ResultSet rs = check.executeQuery()) {
                if (rs.next()) {
                    return;
                }
            }
        }
        String sql = """
                INSERT INTO api_key_scopes (api_key_id, path_pattern, allowed_methods, is_active)
                VALUES (?, '/**', '["GET"]'::jsonb, true)
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, apiKeyId);
            ps.executeUpdate();
        }
    }

    private static String sha256(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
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
    @DisplayName("API_KEY 정책 라우팅에 X-API-Key 없이 요청하면 401을 반환한다")
    void missingApiKeyReturns401() {
        ResponseEntity<String> response = restTemplate.getForEntity("/anything", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("API_KEY 정책 라우팅에 유효한 X-API-Key로 요청하면 다운스트림까지 프록시된다")
    void validApiKeyPassesThrough() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-API-Key", RAW_KEY);
        HttpEntity<Void> entity = new HttpEntity<>(headers);

        ResponseEntity<String> response =
                restTemplate.exchange("/anything", org.springframework.http.HttpMethod.GET, entity, String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }
}
