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
 * 로컬에 경량 HTTP 서버를 띄워 실제 JWKS 엔드포인트를 서빙하는 테스트 유틸.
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

    public void updateKeys(JWKSet jwkSet) {
        this.responseBody = jwkSet.toString();
        this.responseStatus.set(200);
    }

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
