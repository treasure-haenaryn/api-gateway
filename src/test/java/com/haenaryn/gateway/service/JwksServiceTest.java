package com.haenaryn.gateway.service;

import com.haenaryn.gateway.config.JwtConfig;
import com.haenaryn.gateway.support.LocalJwksServer;
import com.haenaryn.gateway.support.TestJwtIssuer;
import com.nimbusds.jose.jwk.JWKSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.KeyPair;
import java.security.PublicKey;

import static org.assertj.core.api.Assertions.assertThat;

class JwksServiceTest {

    private static final String KID_A = "kid-a";
    private static final String KID_B = "kid-b";

    private LocalJwksServer localJwksServer;
    private JwtConfig jwtConfig;
    private JwksService jwksService;

    private KeyPair keyPairA;
    private KeyPair keyPairB;

    @BeforeEach
    void setUp() {
        keyPairA = TestJwtIssuer.generateEcKeyPair();
        keyPairB = TestJwtIssuer.generateEcKeyPair();

        JWKSet initialJwkSet = LocalJwksServer.toJwkSet(TestJwtIssuer.publicKey(keyPairA), KID_A);
        localJwksServer = LocalJwksServer.start(initialJwkSet);

        jwtConfig = new JwtConfig();
        ReflectionTestUtils.setField(jwtConfig, "jwksUri", localJwksServer.jwksUri());

        jwksService = new JwksService(jwtConfig);
    }

    @AfterEach
    void tearDown() {
        localJwksServer.close();
    }

    // PublicKey 구현체(sun.security.ec.ECPublicKeyImpl 등)의 equals() 신뢰성 대신
    // X.509 인코딩된 바이트로 값 동일성을 비교한다.
    private static void assertSameKey(PublicKey actual, PublicKey expected) {
        assertThat(actual).isNotNull();
        assertThat(actual.getEncoded()).isEqualTo(expected.getEncoded());
    }

    @Test
    @DisplayName("run() 호출 시 JWKS를 로드해 공개키 캐시를 채운다")
    void runLoadsJwksSuccessfully() {
        jwksService.run(null);

        assertThat(jwksService.hasPublicKeys()).isTrue();
        assertSameKey(jwksService.getPublicKey(KID_A), TestJwtIssuer.publicKey(keyPairA));
    }

    @Test
    @DisplayName("최초 로드가 실패하면 공개키 캐시가 비어있다")
    void initialLoadFailureLeavesCacheEmpty() {
        localJwksServer.respondWithServerError();

        jwksService.run(null);

        assertThat(jwksService.hasPublicKeys()).isFalse();
        assertThat(jwksService.getPublicKey(KID_A)).isNull();
    }

    @Test
    @DisplayName("로드 성공 후 재로드가 실패하면 기존 캐시를 그대로 유지한다")
    void reloadFailureKeepsExistingCache() {
        jwksService.run(null);
        assertThat(jwksService.hasPublicKeys()).isTrue();

        localJwksServer.respondWithServerError();
        jwksService.scheduledRefresh();

        // 재로드는 실패했지만 기존에 로드된 kid-a 공개키는 그대로 조회 가능해야 한다
        assertSameKey(jwksService.getPublicKey(KID_A), TestJwtIssuer.publicKey(keyPairA));
    }

    @Test
    @DisplayName("kid 캐시 미스 시 JWKS를 재로드해 새로 추가된 키를 반영한다")
    void cacheMissTriggersReloadAndPicksUpNewKey() {
        jwksService.run(null);
        assertThat(jwksService.getPublicKey(KID_A)).isNotNull();

        // 키 로테이션 재현: 서버가 kid-b를 포함한 새 JWKS를 서빙하도록 갱신
        JWKSet rotatedJwkSet = LocalJwksServer.toJwkSet(TestJwtIssuer.publicKey(keyPairB), KID_B);
        localJwksServer.updateKeys(rotatedJwkSet);

        // kid-b는 아직 로컬 캐시에 없으므로 getPublicKey 내부에서 재로드가 트리거된다
        PublicKey reloaded = jwksService.getPublicKey(KID_B);

        assertSameKey(reloaded, TestJwtIssuer.publicKey(keyPairB));
    }

    @Test
    @DisplayName("JWKS에 키가 없으면 hasPublicKeys는 false를 유지한다")
    void emptyJwksLeavesCacheEmpty() {
        localJwksServer.updateKeys(new JWKSet());

        jwksService.run(null);

        assertThat(jwksService.hasPublicKeys()).isFalse();
    }
}
