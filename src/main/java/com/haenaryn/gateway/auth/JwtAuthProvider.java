package com.haenaryn.gateway.auth;

import com.haenaryn.gateway.config.JwtConfig;
import com.haenaryn.gateway.service.JwksService;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.ServerRequest;

import java.security.interfaces.ECPublicKey;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

/**
 * Authorization: Bearer JWT 기반 인증.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthProvider implements AuthProvider {

    private static final String BLACKLIST_KEY_PREFIX = "gateway:jwt:blacklist:";

    private final StringRedisTemplate redisTemplate;
    private final JwksService jwksService;
    private final JwtConfig jwtConfig;

    @Override
    public AuthResult authenticate(ServerRequest request) {
        String authHeader = request.headers().firstHeader("Authorization");

        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            log.debug("[JwtAuthProvider] Authorization 헤더 없음 — path: {}", request.path());
            return AuthResult.failure(HttpStatus.UNAUTHORIZED);
        }

        String token = authHeader.substring(7);

        // 1. JWT 파싱 (nimbus-jose-jwt)
        SignedJWT signedJWT;
        try {
            signedJWT = SignedJWT.parse(token);
        } catch (Exception e) {
            log.warn("[JwtAuthProvider] JWT 파싱 실패 — path: {}", request.path());
            return AuthResult.failure(HttpStatus.UNAUTHORIZED);
        }

        // 2. kid 추출
        String kid = signedJWT.getHeader().getKeyID();
        if (kid == null) {
            log.warn("[JwtAuthProvider] JWT kid 없음 — path: {}", request.path());
            return AuthResult.failure(HttpStatus.UNAUTHORIZED);
        }

        // 3. 공개키 조회 (로컬 캐시 → JWKS 재로드)
        ECPublicKey publicKey = (ECPublicKey) jwksService.getPublicKey(kid);
        if (publicKey == null) {
            log.warn("[JwtAuthProvider] 공개키 없음 — kid: {}", kid);
            return AuthResult.failure(HttpStatus.UNAUTHORIZED);
        }

        // 4. ES256 서명 검증
        try {
            JWSVerifier verifier = new ECDSAVerifier(publicKey);
            if (!signedJWT.verify(verifier)) {
                log.warn("[JwtAuthProvider] JWT 서명 검증 실패 — path: {}", request.path());
                return AuthResult.failure(HttpStatus.UNAUTHORIZED);
            }
        } catch (Exception e) {
            log.warn("[JwtAuthProvider] JWT 서명 검증 오류 — path: {}, reason: {}", request.path(), e.getMessage());
            return AuthResult.failure(HttpStatus.UNAUTHORIZED);
        }

        // 5. Claims 추출 및 만료 검증
        JWTClaimsSet claims;
        try {
            claims = signedJWT.getJWTClaimsSet();
        } catch (Exception e) {
            log.warn("[JwtAuthProvider] JWT Claims 파싱 실패 — path: {}", request.path());
            return AuthResult.failure(HttpStatus.UNAUTHORIZED);
        }

        Date expiration = claims.getExpirationTime();
        if (expiration == null || expiration.before(new Date())) {
            log.warn("[JwtAuthProvider] JWT 만료 — sub: {}, path: {}", claims.getSubject(), request.path());
            return AuthResult.failure(HttpStatus.UNAUTHORIZED);
        }

        // 6. 블랙리스트 확인 (JTI 기반)
        if (jwtConfig.isBlacklistEnabled()) {
            String jti = claims.getJWTID();
            if (jti != null && isBlacklisted(jti)) {
                log.warn("[JwtAuthProvider] 블랙리스트 토큰 — jti: {}, path: {}", jti, request.path());
                return AuthResult.failure(HttpStatus.UNAUTHORIZED);
            }
        }

        // 7. 요청 속성에 주입할 사용자 정보
        Map<String, Object> attributes = new HashMap<>();
        attributes.put("jwtSub", claims.getSubject());
        try {
            attributes.put("jwtRole", claims.getStringClaim("role"));
            attributes.put("jwtEmail", claims.getStringClaim("email"));
        } catch (Exception e) {
            log.warn("[JwtAuthProvider] JWT claim 추출 오류 — sub: {}", claims.getSubject(), e);
        }

        log.debug("[JwtAuthProvider] JWT 검증 성공 — sub: {}, path: {}", claims.getSubject(), request.path());
        return AuthResult.success(attributes);
    }

    // TTL = 토큰 남은 만료 시간 → 토큰 만료 시 Redis에서도 자동 삭제
    private boolean isBlacklisted(String jti) {
        try {
            Boolean exists = redisTemplate.hasKey(BLACKLIST_KEY_PREFIX + jti);
            return Boolean.TRUE.equals(exists);
        } catch (Exception e) {
            // Redis 장애 시 관용적 정책 → 블랙리스트 스킵 (서비스 중단 방지)
            log.error("[JwtAuthProvider] Redis 블랙리스트 조회 오류 — 스킵", e);
            return false;
        }
    }
}
