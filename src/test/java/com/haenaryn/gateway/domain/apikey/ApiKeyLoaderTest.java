package com.haenaryn.gateway.domain.apikey;

import com.haenaryn.gateway.cache.CacheConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCacheManager;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ApiKeyLoaderTest {

    private ApiKeyRepository apiKeyRepository;
    private ApiKeyScopeRepository apiKeyScopeRepository;
    private CacheManager cacheManager;
    private ApiKeyLoader apiKeyLoader;

    @BeforeEach
    void setUp() {
        apiKeyRepository = mock(ApiKeyRepository.class);
        apiKeyScopeRepository = mock(ApiKeyScopeRepository.class);

        CaffeineCacheManager manager = new CaffeineCacheManager();
        manager.setCacheNames(List.of(CacheConfig.API_KEY_CACHE, CacheConfig.API_SCOPE_CACHE));
        cacheManager = manager;

        apiKeyLoader = new ApiKeyLoader(apiKeyRepository, apiKeyScopeRepository, cacheManager);
    }

    // keyHash는 refreshApiKey 로그에서 substring(0, 8)을 호출하므로 8자 이상으로 구성한다.
    private ApiKeyRecord.ApiKeyRecordBuilder baseApiKey(Long id, String keyHash) {
        return ApiKeyRecord.builder()
                .id(id)
                .keyPrefix("pfx_" + id)
                .keyHash(keyHash)
                .name("test-key-" + id)
                .keyType(ApiKeyType.EXTERNAL)
                .isActive(true)
                .isDeleted(false);
    }

    private ApiKeyScopeRecord.ApiKeyScopeRecordBuilder baseScope(Long id, Long apiKeyId) {
        return ApiKeyScopeRecord.builder()
                .id(id)
                .apiKeyId(apiKeyId)
                .pathPattern("/api/**")
                .allowedMethods(List.of("GET"))
                .isActive(true);
    }

    // ---------- loadApiKeys ----------

    @Test
    @DisplayName("loadApiKeys 호출 시 활성 API Key가 캐시에 반영된다")
    void loadApiKeysPopulatesKeyCache() {
        when(apiKeyRepository.findAllActive()).thenReturn(List.of(
                baseApiKey(1L, "hash-aaaa1").build(),
                baseApiKey(2L, "hash-bbbb2").build()
        ));
        when(apiKeyScopeRepository.findAllActive()).thenReturn(List.of());

        apiKeyLoader.loadApiKeys();

        Cache cache = cacheManager.getCache(CacheConfig.API_KEY_CACHE);
        assertThat(cache.get("hash-aaaa1", ApiKeyRecord.class)).isNotNull();
        assertThat(cache.get("hash-bbbb2", ApiKeyRecord.class)).isNotNull();
    }

    @Test
    @DisplayName("loadApiKeys 호출 시 스코프가 apiKeyId 기준으로 그룹핑되어 캐시에 반영된다")
    void loadApiKeysPopulatesScopeCache() {
        when(apiKeyRepository.findAllActive()).thenReturn(List.of());
        when(apiKeyScopeRepository.findAllActive()).thenReturn(List.of(
                baseScope(10L, 1L).build(),
                baseScope(11L, 1L).build(),
                baseScope(12L, 2L).build()
        ));

        apiKeyLoader.loadApiKeys();

        Cache scopeCache = cacheManager.getCache(CacheConfig.API_SCOPE_CACHE);
        @SuppressWarnings("unchecked")
        List<ApiKeyScopeRecord> scopesForKey1 = scopeCache.get(1L, List.class);
        @SuppressWarnings("unchecked")
        List<ApiKeyScopeRecord> scopesForKey2 = scopeCache.get(2L, List.class);

        assertThat(scopesForKey1).hasSize(2);
        assertThat(scopesForKey2).hasSize(1);
    }

    @Test
    @DisplayName("loadApiKeys 재실행 시 더 이상 존재하지 않는 API Key는 캐시에서 제거된다")
    void loadApiKeysEvictsStaleKeyEntries() {
        when(apiKeyScopeRepository.findAllActive()).thenReturn(List.of());
        when(apiKeyRepository.findAllActive()).thenReturn(List.of(baseApiKey(1L, "hash-aaaa1").build()));
        apiKeyLoader.loadApiKeys();

        Cache cache = cacheManager.getCache(CacheConfig.API_KEY_CACHE);
        assertThat(cache.get("hash-aaaa1", ApiKeyRecord.class)).isNotNull();

        // hash-aaaa1이 삭제되고 hash-bbbb2만 남은 상황을 재현
        when(apiKeyRepository.findAllActive()).thenReturn(List.of(baseApiKey(2L, "hash-bbbb2").build()));
        apiKeyLoader.loadApiKeys();

        assertThat(cache.get("hash-aaaa1", ApiKeyRecord.class)).isNull();
        assertThat(cache.get("hash-bbbb2", ApiKeyRecord.class)).isNotNull();
    }

    @Test
    @DisplayName("loadApiKeys 재실행 시 더 이상 존재하지 않는 API Key의 스코프도 캐시에서 제거된다")
    void loadApiKeysEvictsStaleScopeEntries() {
        when(apiKeyRepository.findAllActive()).thenReturn(List.of());
        when(apiKeyScopeRepository.findAllActive()).thenReturn(List.of(baseScope(10L, 1L).build()));
        apiKeyLoader.loadApiKeys();

        Cache scopeCache = cacheManager.getCache(CacheConfig.API_SCOPE_CACHE);
        assertThat(scopeCache.get(1L)).isNotNull();

        // apiKeyId=1의 스코프가 사라지고 apiKeyId=2의 스코프만 남은 상황을 재현
        when(apiKeyScopeRepository.findAllActive()).thenReturn(List.of(baseScope(11L, 2L).build()));
        apiKeyLoader.loadApiKeys();

        assertThat(scopeCache.get(1L)).isNull();
        assertThat(scopeCache.get(2L)).isNotNull();
    }

    // ---------- refreshApiKey ----------

    @Test
    @DisplayName("refreshApiKey: DB에서 활성 상태로 조회되면 캐시가 갱신되고 스코프도 함께 갱신된다")
    void refreshApiKeyUpdatesActiveKeyAndScope() {
        when(apiKeyRepository.findByKeyHash("hash-aaaa1"))
                .thenReturn(Optional.of(baseApiKey(1L, "hash-aaaa1").name("updated-name").build()));
        when(apiKeyScopeRepository.findByApiKeyId(1L))
                .thenReturn(List.of(baseScope(10L, 1L).build()));

        apiKeyLoader.refreshApiKey("hash-aaaa1");

        Cache keyCache = cacheManager.getCache(CacheConfig.API_KEY_CACHE);
        ApiKeyRecord cached = keyCache.get("hash-aaaa1", ApiKeyRecord.class);
        assertThat(cached).isNotNull();
        assertThat(cached.getName()).isEqualTo("updated-name");

        Cache scopeCache = cacheManager.getCache(CacheConfig.API_SCOPE_CACHE);
        assertThat(scopeCache.get(1L)).isNotNull();
    }

    @Test
    @DisplayName("refreshApiKey: 스코프가 DB에 없으면 스코프 캐시에서 제거된다")
    void refreshApiKeyEvictsScopeWhenNoneFound() {
        when(apiKeyRepository.findByKeyHash("hash-aaaa1"))
                .thenReturn(Optional.of(baseApiKey(1L, "hash-aaaa1").build()));
        when(apiKeyScopeRepository.findByApiKeyId(1L)).thenReturn(List.of());

        // 사전에 스코프 캐시에 값이 있던 상태를 재현
        cacheManager.getCache(CacheConfig.API_SCOPE_CACHE).put(1L, List.of(baseScope(10L, 1L).build()));

        apiKeyLoader.refreshApiKey("hash-aaaa1");

        Cache scopeCache = cacheManager.getCache(CacheConfig.API_SCOPE_CACHE);
        assertThat(scopeCache.get(1L)).isNull();
    }

    @Test
    @DisplayName("refreshApiKey: DB에서 비활성 상태로 조회되면 캐시와 스코프 캐시에서 모두 제거된다")
    void refreshApiKeyEvictsInactiveKey() {
        when(apiKeyScopeRepository.findAllActive()).thenReturn(List.of());
        when(apiKeyRepository.findAllActive()).thenReturn(List.of(baseApiKey(1L, "hash-aaaa1").build()));
        apiKeyLoader.loadApiKeys();

        when(apiKeyRepository.findByKeyHash("hash-aaaa1"))
                .thenReturn(Optional.of(baseApiKey(1L, "hash-aaaa1").isActive(false).build()));

        apiKeyLoader.refreshApiKey("hash-aaaa1");

        Cache keyCache = cacheManager.getCache(CacheConfig.API_KEY_CACHE);
        Cache scopeCache = cacheManager.getCache(CacheConfig.API_SCOPE_CACHE);
        assertThat(keyCache.get("hash-aaaa1", ApiKeyRecord.class)).isNull();
        assertThat(scopeCache.get(1L)).isNull();
    }

    @Test
    @DisplayName("refreshApiKey: DB에 아예 없으면 캐시에서 제거된다")
    void refreshApiKeyEvictsWhenNotFoundInDb() {
        when(apiKeyScopeRepository.findAllActive()).thenReturn(List.of());
        when(apiKeyRepository.findAllActive()).thenReturn(List.of(baseApiKey(1L, "hash-aaaa1").build()));
        apiKeyLoader.loadApiKeys();

        when(apiKeyRepository.findByKeyHash("hash-aaaa1")).thenReturn(Optional.empty());
        apiKeyLoader.refreshApiKey("hash-aaaa1");

        Cache keyCache = cacheManager.getCache(CacheConfig.API_KEY_CACHE);
        assertThat(keyCache.get("hash-aaaa1", ApiKeyRecord.class)).isNull();
    }
}
