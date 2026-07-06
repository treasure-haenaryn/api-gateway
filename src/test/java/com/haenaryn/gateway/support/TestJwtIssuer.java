package com.haenaryn.gateway.support;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Date;

/**
 * 필터/서비스 단위 테스트에서 ES256 키쌍과 서명된 JWT를 만들기 위한 유틸.
 */
public final class TestJwtIssuer {

    private TestJwtIssuer() {
    }

    public static KeyPair generateEcKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException | java.security.InvalidAlgorithmParameterException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String issue(ECPrivateKey privateKey, String kid, String subject,
                                String role, String email, Date expiration, String jti) {
        try {
            JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.ES256)
                    .keyID(kid)
                    .build();

            JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                    .subject(subject)
                    .expirationTime(expiration);
            if (role != null) claims.claim("role", role);
            if (email != null) claims.claim("email", email);
            if (jti != null) claims.jwtID(jti);

            SignedJWT signedJWT = new SignedJWT(header, claims.build());
            signedJWT.sign(new ECDSASigner(privateKey));
            return signedJWT.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    public static ECPublicKey publicKey(KeyPair keyPair) {
        return (ECPublicKey) keyPair.getPublic();
    }

    public static ECPrivateKey privateKey(KeyPair keyPair) {
        return (ECPrivateKey) keyPair.getPrivate();
    }
}
