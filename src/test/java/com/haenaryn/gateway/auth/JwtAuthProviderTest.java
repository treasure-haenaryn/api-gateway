package com.haenaryn.gateway.auth;

import com.haenaryn.gateway.config.JwtConfig;
import com.haenaryn.gateway.service.JwksService;
import com.haenaryn.gateway.support.TestJwtIssuer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.function.ServerRequest;

import java.security.KeyPair;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.util.Date;
import java.util.UUID;

import static com.haenaryn.gateway.support.ServerRequestTestSupport.of;
import static com.haenaryn.gateway.support.ServerRequestTestSupport.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JwtAuthProviderTest {

    private static final String KID = "test-key-1";

    private KeyPair keyPair;
    private ECPrivateKey privateKey;
    private ECPublicKey publicKey;

    private StringRedisTemplate redisTemplate;
    private JwksService jwksService;
    private JwtConfig jwtConfig;
    private JwtAuthProvider provider;

    @BeforeEach
    void setUp() {
        keyPair = TestJwtIssuer.generateEcKeyPair();
        privateKey = TestJwtIssuer.privateKey(keyPair);
        publicKey = TestJwtIssuer.publicKey(keyPair);

        redisTemplate = mock(StringRedisTemplate.class);
        jwksService = mock(JwksService.class);

        jwtConfig = new JwtConfig();
        ReflectionTestUtils.setField(jwtConfig, "blacklistEnabled", true);

        provider = new JwtAuthProvider(redisTemplate, jwksService, jwtConfig);
    }

    private String validToken() {
        return TestJwtIssuer.issue(privateKey, KID, "user-1", "USER", "user@test.com",
                new Date(System.currentTimeMillis() + 60_000), UUID.randomUUID().toString());
    }

    @Test
    @DisplayName("Authorization 헤더가 없으면 인증 실패(401)를 반환한다")
    void missingAuthorizationHeaderFailsWith401() {
        ServerRequest req = of(request("GET", "/api/orders"));

        AuthResult result = provider.authenticate(req);

        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.getErrorStatus().value()).isEqualTo(401);
    }

    @Test
    @DisplayName("JWT 파싱에 실패하면 인증 실패(401)를 반환한다")
    void malformedTokenFailsWith401() {
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("Authorization", "Bearer not-a-jwt");
        ServerRequest req = of(servletRequest);

        AuthResult result = provider.authenticate(req);

        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.getErrorStatus().value()).isEqualTo(401);
    }

    @Test
    @DisplayName("kid에 해당하는 공개키를 찾을 수 없으면 인증 실패(401)를 반환한다")
    void noPublicKeyForKidFailsWith401() {
        when(jwksService.getPublicKey(anyString())).thenReturn(null);
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("Authorization", "Bearer " + validToken());
        ServerRequest req = of(servletRequest);

        AuthResult result = provider.authenticate(req);

        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.getErrorStatus().value()).isEqualTo(401);
    }

    @Test
    @DisplayName("다른 키로 서명된(위조된) JWT는 서명 검증에 실패해 인증 실패(401)를 반환한다")
    void invalidSignatureFailsWith401() {
        KeyPair otherKeyPair = TestJwtIssuer.generateEcKeyPair();
        // 공개키는 신뢰된 키를 반환하지만, 토큰은 다른 개인키로 서명됨
        when(jwksService.getPublicKey(KID)).thenReturn(publicKey);
        String tamperedToken = TestJwtIssuer.issue(
                TestJwtIssuer.privateKey(otherKeyPair), KID, "user-1", "USER", "user@test.com",
                new Date(System.currentTimeMillis() + 60_000), UUID.randomUUID().toString());

        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("Authorization", "Bearer " + tamperedToken);
        ServerRequest req = of(servletRequest);

        AuthResult result = provider.authenticate(req);

        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.getErrorStatus().value()).isEqualTo(401);
    }

    @Test
    @DisplayName("만료된 JWT는 인증 실패(401)를 반환한다")
    void expiredTokenFailsWith401() {
        when(jwksService.getPublicKey(KID)).thenReturn(publicKey);
        String expiredToken = TestJwtIssuer.issue(privateKey, KID, "user-1", "USER", "user@test.com",
                new Date(System.currentTimeMillis() - 60_000), UUID.randomUUID().toString());

        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("Authorization", "Bearer " + expiredToken);
        ServerRequest req = of(servletRequest);

        AuthResult result = provider.authenticate(req);

        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.getErrorStatus().value()).isEqualTo(401);
    }

    @Test
    @DisplayName("블랙리스트에 등록된 JTI는 인증 실패(401)를 반환한다")
    void blacklistedJtiFailsWith401() {
        when(jwksService.getPublicKey(KID)).thenReturn(publicKey);
        when(redisTemplate.hasKey(anyString())).thenReturn(true);

        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("Authorization", "Bearer " + validToken());
        ServerRequest req = of(servletRequest);

        AuthResult result = provider.authenticate(req);

        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.getErrorStatus().value()).isEqualTo(401);
    }

    @Test
    @DisplayName("유효한 JWT는 인증에 성공하고 jwtSub/jwtRole/jwtEmail이 결과 속성에 담긴다")
    void validTokenSucceedsAndReturnsClaims() {
        when(jwksService.getPublicKey(KID)).thenReturn(publicKey);
        when(redisTemplate.hasKey(anyString())).thenReturn(false);

        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("Authorization", "Bearer " + validToken());
        ServerRequest req = of(servletRequest);

        AuthResult result = provider.authenticate(req);

        assertThat(result.isAuthenticated()).isTrue();
        assertThat(result.getAttributes()).containsEntry("jwtSub", "user-1");
        assertThat(result.getAttributes()).containsEntry("jwtRole", "USER");
        assertThat(result.getAttributes()).containsEntry("jwtEmail", "user@test.com");
    }
}
