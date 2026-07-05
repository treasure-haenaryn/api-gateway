package com.haenaryn.gateway.filter;

import com.haenaryn.gateway.config.JwtConfig;
import com.haenaryn.gateway.service.JwksService;
import com.haenaryn.gateway.support.TestJwtIssuer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.security.KeyPair;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static com.haenaryn.gateway.support.ServerRequestTestSupport.of;
import static com.haenaryn.gateway.support.ServerRequestTestSupport.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JwtFilterTest {

    private static final String KID = "test-key-1";

    private KeyPair keyPair;
    private ECPrivateKey privateKey;
    private ECPublicKey publicKey;

    private StringRedisTemplate redisTemplate;
    private JwksService jwksService;
    private JwtConfig jwtConfig;
    private JwtFilter filter;

    @BeforeEach
    void setUp() {
        keyPair = TestJwtIssuer.generateEcKeyPair();
        privateKey = TestJwtIssuer.privateKey(keyPair);
        publicKey = TestJwtIssuer.publicKey(keyPair);

        redisTemplate = mock(StringRedisTemplate.class);
        jwksService = mock(JwksService.class);

        jwtConfig = new JwtConfig();
        ReflectionTestUtils.setField(jwtConfig, "blacklistEnabled", true);

        filter = new JwtFilter(redisTemplate, jwksService, jwtConfig);
    }

    @SuppressWarnings("unchecked")
    private HandlerFunction<ServerResponse> okHandler() throws Exception {
        HandlerFunction<ServerResponse> next = mock(HandlerFunction.class);
        when(next.handle(any())).thenReturn(ServerResponse.ok().build());
        return next;
    }

    private String validToken() {
        return TestJwtIssuer.issue(privateKey, KID, "user-1", "USER", "user@test.com",
                new Date(System.currentTimeMillis() + 60_000), UUID.randomUUID().toString());
    }

    @Test
    @DisplayName("Authorization 헤더가 없으면 검증을 스킵하고 통과한다 (공개 API)")
    void noAuthorizationHeaderSkips() throws Exception {
        ServerRequest req = of(request("GET", "/api/public"));
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = filter.filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(200);
    }

    @Test
    @DisplayName("API Key로 이미 인증된 요청은 JWT 검증을 스킵한다 (상호 배타적 인증)")
    void skipsWhenApiKeyAlreadyAuthenticated() throws Exception {
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.setAttribute("apiKeyId", 1L);
        servletRequest.addHeader("Authorization", "Bearer garbage-token");
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = filter.filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(200);
    }

    @Test
    @DisplayName("JWT 파싱에 실패하면 401을 반환한다")
    void malformedTokenReturns401() throws Exception {
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("Authorization", "Bearer not-a-jwt");
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = filter.filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(401);
        verify(next, never()).handle(any());
    }

    @Test
    @DisplayName("kid에 해당하는 공개키를 찾을 수 없으면 401을 반환한다")
    void noPublicKeyForKidReturns401() throws Exception {
        when(jwksService.getPublicKey(anyString())).thenReturn(null);
        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("Authorization", "Bearer " + validToken());
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = filter.filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(401);
    }

    @Test
    @DisplayName("다른 키로 서명된(위조된) JWT는 서명 검증에 실패해 401을 반환한다")
    void invalidSignatureReturns401() throws Exception {
        KeyPair otherKeyPair = TestJwtIssuer.generateEcKeyPair();
        // 공개키는 신뢰된 키를 반환하지만, 토큰은 다른 개인키로 서명됨
        when(jwksService.getPublicKey(KID)).thenReturn(publicKey);
        String tamperedToken = TestJwtIssuer.issue(
                TestJwtIssuer.privateKey(otherKeyPair), KID, "user-1", "USER", "user@test.com",
                new Date(System.currentTimeMillis() + 60_000), UUID.randomUUID().toString());

        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("Authorization", "Bearer " + tamperedToken);
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = filter.filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(401);
    }

    @Test
    @DisplayName("만료된 JWT는 401을 반환한다")
    void expiredTokenReturns401() throws Exception {
        when(jwksService.getPublicKey(KID)).thenReturn(publicKey);
        String expiredToken = TestJwtIssuer.issue(privateKey, KID, "user-1", "USER", "user@test.com",
                new Date(System.currentTimeMillis() - 60_000), UUID.randomUUID().toString());

        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("Authorization", "Bearer " + expiredToken);
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = filter.filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(401);
    }

    @Test
    @DisplayName("블랙리스트에 등록된 JTI는 401을 반환한다")
    void blacklistedJtiReturns401() throws Exception {
        when(jwksService.getPublicKey(KID)).thenReturn(publicKey);
        when(redisTemplate.hasKey(anyString())).thenReturn(true);

        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("Authorization", "Bearer " + validToken());
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = filter.filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(401);
    }

    @Test
    @DisplayName("유효한 JWT는 통과하고 jwtSub/jwtRole/jwtEmail 속성이 주입된다")
    void validTokenPassesAndInjectsClaims() throws Exception {
        when(jwksService.getPublicKey(KID)).thenReturn(publicKey);
        when(redisTemplate.hasKey(anyString())).thenReturn(false);

        MockHttpServletRequest servletRequest = request("GET", "/api/orders");
        servletRequest.addHeader("Authorization", "Bearer " + validToken());
        ServerRequest req = of(servletRequest);
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = filter.filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(200);
        assertThat(req.attributes().get("jwtSub")).isEqualTo("user-1");
        assertThat(req.attributes().get("jwtRole")).isEqualTo("USER");
        assertThat(req.attributes().get("jwtEmail")).isEqualTo("user@test.com");
    }

    @Test
    @DisplayName("/fallback, /actuator, /error 경로는 JWT 검증 없이 통과한다")
    void skipsInfraPaths() throws Exception {
        for (String path : List.of("/fallback", "/actuator/health", "/error")) {
            ServerRequest req = of(request("GET", path));
            HandlerFunction<ServerResponse> next = okHandler();

            ServerResponse response = filter.filter(req, next);

            assertThat(response.statusCode().value()).isEqualTo(200);
        }
    }
}
