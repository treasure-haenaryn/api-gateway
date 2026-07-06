package com.haenaryn.gateway.auth;

import com.haenaryn.gateway.cache.CacheConfig;
import com.haenaryn.gateway.domain.apikey.ApiKeyRecord;
import com.haenaryn.gateway.domain.apikey.ApiKeyRepository;
import com.haenaryn.gateway.domain.apikey.ApiKeyType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.function.ServerRequest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.Executor;

import static com.haenaryn.gateway.support.ServerRequestTestSupport.of;
import static com.haenaryn.gateway.support.ServerRequestTestSupport.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class ApiKeyAuthProviderTest {

    private static final String RAW_KEY = "test-api-key-secret";

    private CacheManager cacheManager;
    private ApiKeyRepository apiKeyRepository;
    // 테스트에서는 비동기 실행을 즉시 동기 실행으로 대체해 검증을 단순화한다.
    private final Executor syncExecutor = Runnable::run;
    private ApiKeyAuthProvider provider;

    @BeforeEach
    void setUp() {
        CaffeineCacheManager manager = new CaffeineCacheManager();
        manager.setCacheNames(List.of(CacheConfig.API_KEY_CACHE, CacheConfig.API_SCOPE_CACHE));
        cacheManager = manager;

        apiKeyRepository = mock(ApiKeyRepository.class);
        provider = new ApiKeyAuthProvider(cacheManager, apiKeyRepository, syncExecutor);
    }

    private void putInCache(ApiKeyRecord record) {
        Cache cache = cacheManager.getCache(CacheConfig.API_KEY_CACHE);
        cache.put(record.getKeyHash(), record);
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

    private ApiKeyRecord.ApiKeyRecordBuilder baseRecord() {
        return ApiKeyRecord.builder()
                .id(1L)
                .keyPrefix("gw_sk_te")
                .keyHash(sha256(RAW_KEY))
                .name("test-key")
                .keyType(ApiKeyType.EXTERNAL)
                .isActive(true)
                .isDeleted(false)
                .createdAt(LocalDateTime.now())
                .updatedAt(LocalDateTime.now());
    }

    @Test
    @DisplayName("X-API-Key 헤더가 없으면 인증 실패(401)를 반환한다")
    void missingHeaderFailsWith401() {
        ServerRequest req = of(request("GET", "/api/orders"));

        AuthResult result = provider.authenticate(req);

        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.getErrorStatus().value()).isEqualTo(401);
    }

    @Test
    @DisplayName("캐시에 없는 API Key는 인증 실패(401)를 반환한다 (DB 조회 없음)")
    void unknownKeyFailsWith401() {
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("X-API-Key", "unknown-key");
        ServerRequest req = of(servletRequest);

        AuthResult result = provider.authenticate(req);

        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.getErrorStatus().value()).isEqualTo(401);
    }

    @Test
    @DisplayName("비활성화된 API Key는 인증 실패(401)를 반환한다")
    void inactiveKeyFailsWith401() {
        putInCache(baseRecord().isActive(false).build());
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("X-API-Key", RAW_KEY);
        ServerRequest req = of(servletRequest);

        AuthResult result = provider.authenticate(req);

        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.getErrorStatus().value()).isEqualTo(401);
    }

    @Test
    @DisplayName("만료된 API Key는 인증 실패(401)를 반환한다")
    void expiredKeyFailsWith401() {
        putInCache(baseRecord().expiresAt(LocalDateTime.now().minusDays(1)).build());
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("X-API-Key", RAW_KEY);
        ServerRequest req = of(servletRequest);

        AuthResult result = provider.authenticate(req);

        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.getErrorStatus().value()).isEqualTo(401);
    }

    @Test
    @DisplayName("IP 화이트리스트에 없는 클라이언트는 인증 실패(403)를 반환한다")
    void ipNotWhitelistedFailsWith403() {
        putInCache(baseRecord().ipWhitelist(List.of("10.0.0.1")).build());
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("X-API-Key", RAW_KEY);
        servletRequest.setRemoteAddr("192.168.0.5");
        ServerRequest req = of(servletRequest);

        AuthResult result = provider.authenticate(req);

        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.getErrorStatus().value()).isEqualTo(403);
    }

    @Test
    @DisplayName("IP 화이트리스트에 클라이언트 IP가 포함되어 있으면 인증에 성공한다")
    void ipWhitelistedSucceeds() {
        // request()/ServerRequestTestSupport 기본 remoteAddr는 127.0.0.1
        putInCache(baseRecord().ipWhitelist(List.of("127.0.0.1", "10.0.0.1")).build());
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("X-API-Key", RAW_KEY);
        ServerRequest req = of(servletRequest);

        AuthResult result = provider.authenticate(req);

        assertThat(result.isAuthenticated()).isTrue();
    }

    @Test
    @DisplayName("유효한 API Key는 인증에 성공하고 apiKeyId/apiKeyPrefix가 결과 속성에 담긴다")
    void validKeySucceedsAndReturnsAttributes() {
        ApiKeyRecord record = baseRecord()
                .lastUsedAt(LocalDateTime.now().minusMinutes(10)) // 1시간 이내 → 업데이트 스킵
                .build();
        putInCache(record);
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("X-API-Key", RAW_KEY);
        ServerRequest req = of(servletRequest);

        AuthResult result = provider.authenticate(req);

        assertThat(result.isAuthenticated()).isTrue();
        assertThat(result.getAttributes()).containsEntry("apiKeyId", 1L);
        assertThat(result.getAttributes()).containsEntry("apiKeyPrefix", "gw_sk_te");
        // 최근 사용 이력이 1시간 이내이므로 DB 업데이트는 호출되지 않아야 한다
        verify(apiKeyRepository, never()).updateLastUsedAt(anyLong());
    }

    @Test
    @DisplayName("last_used_at이 1시간을 초과했으면 비동기(테스트에서는 동기) 갱신이 호출된다")
    void updatesLastUsedAtWhenStale() {
        ApiKeyRecord record = baseRecord()
                .lastUsedAt(LocalDateTime.now().minusHours(2))
                .build();
        putInCache(record);
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("X-API-Key", RAW_KEY);
        ServerRequest req = of(servletRequest);

        provider.authenticate(req);

        verify(apiKeyRepository, times(1)).updateLastUsedAt(1L);
    }

    @Test
    @DisplayName("API Key 캐시 자체를 찾을 수 없으면 인증 실패(500)를 반환한다")
    void cacheMissingFailsWith500() {
        // apiKeyCache를 등록하지 않은 CacheManager → getCache가 null을 반환하는 상황 재현
        CaffeineCacheManager brokenManager = new CaffeineCacheManager();
        brokenManager.setCacheNames(List.of("unrelatedCache"));
        ApiKeyAuthProvider brokenProvider = new ApiKeyAuthProvider(brokenManager, apiKeyRepository, syncExecutor);

        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("X-API-Key", RAW_KEY);
        ServerRequest req = of(servletRequest);

        AuthResult result = brokenProvider.authenticate(req);

        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.getErrorStatus().value()).isEqualTo(500);
    }
}
