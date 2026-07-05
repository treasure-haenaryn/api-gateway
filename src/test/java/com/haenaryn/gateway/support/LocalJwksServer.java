package com.haenaryn.gateway.support;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.interfaces.ECPublicKey;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 로컬에 경량 HTTP 서버({@code com.sun.net.httpserver.HttpServer})를 띄워 실제 JWKS
 * 엔드포인트를 서빙하고, {@code JwtConfig}의 jwks-uri가 이 서버를 가리키게 해
 * 프로덕션 코드와 동일한 "HTTP로 JWKS를 읽어오는" 경로를 그대로 검증한다.
 */
public final class LocalJwksServer implements AutoCloseable {

    private static final String PATH = "/.well-known/jwks.json";

    private final HttpServer server;
    private volatile String responseBody;
    private final AtomicInteger responseStatus = new AtomicInteger(200);

    private LocalJwksServer(HttpServer server, String initialBody) {
        this.server = server;
        this.responseBody = initialBody;
    }

    public static LocalJwksServer start(JWKSet initialJwkSet) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            LocalJwksServer localJwksServer = new LocalJwksServer(server, initialJwkSet.toString());
            server.createContext(PATH, localJwksServer::handle);
            server.start();
            return localJwksServer;
        } catch (IOException e) {
            throw new IllegalStateException("LocalJwksServer 기동 실패", e);
        }
    }

    // EC 공개키 + kid로 JWKS(JWK Set) 응답 본문을 생성하는 헬퍼
    public static JWKSet toJwkSet(ECPublicKey publicKey, String kid) {
        ECKey ecKey = new ECKey.Builder(Curve.P_256, publicKey)
                .keyID(kid)
                .build();
        return new JWKSet(List.of(ecKey));
    }

    private void handle(HttpExchange exchange) throws IOException {
        int status = responseStatus.get();
        byte[] body = (status == 200 ? responseBody : "error")
                .getBytes(StandardCharsets.UTF_8);

        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(body);
        }
    }

    // 키 로테이션 시나리오 재현: 서빙되는 JWKS 내용을 교체
    public void updateKeys(JWKSet jwkSet) {
        this.responseBody = jwkSet.toString();
        this.responseStatus.set(200);
    }

    // JWKS 로드 실패 시나리오 재현: 5xx 응답으로 전환
    // → HttpURLConnection.getInputStream()이 IOException을 던지므로
    //   JWKSet.load(URL)도 실패해 JwksService의 catch 블록이 실행됨
    public void respondWithServerError() {
        this.responseStatus.set(500);
    }

    public String jwksUri() {
        return "http://localhost:" + server.getAddress().getPort() + PATH;
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
