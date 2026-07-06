package com.haenaryn.gateway.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 통합 테스트에서 게이트웨이 뒤의 다운스트림 서비스 역할을 하는 경량 HTTP 서버.
 * 어떤 경로/메서드로 요청이 와도 200 OK로 응답하며, 마지막으로 수신한 요청의 헤더를 기록한다.
 */
public final class LocalEchoServer implements AutoCloseable {

    private final HttpServer server;
    private final AtomicReference<Map<String, String>> lastRequestHeaders = new AtomicReference<>();

    private LocalEchoServer(HttpServer server) {
        this.server = server;
    }

    public static LocalEchoServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            LocalEchoServer echo = new LocalEchoServer(server);
            server.createContext("/", echo::handle);
            server.start();
            return echo;
        } catch (IOException e) {
            throw new IllegalStateException("LocalEchoServer 기동 실패", e);
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        exchange.getRequestHeaders().forEach((key, values) -> {
            if (!values.isEmpty()) {
                headers.put(key, values.get(0));
            }
        });
        lastRequestHeaders.set(headers);

        byte[] body = "{\"status\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(body);
        }
    }

    public String baseUrl() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    /**
     * 마지막으로 수신한 요청의 헤더 맵.
     */
    public Map<String, String> lastRequestHeaders() {
        return lastRequestHeaders.get();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
