package com.example.demo.service;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpExchange;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import static org.junit.jupiter.api.Assertions.*;

class AiClientTest {
    private HttpServer server;
    private AiClient client;
    private final AtomicReference<String> token = new AtomicReference<>();
    private final AtomicReference<String> operator = new AtomicReference<>();
    private final AtomicReference<String> requestBody = new AtomicReference<>();
    private final AtomicReference<String> upgradeHeader = new AtomicReference<>();

    @BeforeEach void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        client = new AiClient("http://127.0.0.1:" + server.getAddress().getPort(), "internal-test-secret-at-least-32-chars");
    }

    @AfterEach void stop() {
        client.close();
        server.stop(0);
    }

    private void reply(HttpExchange exchange, int status, String type, String body) throws IOException {
        upgradeHeader.set(exchange.getRequestHeaders().getFirst("Upgrade"));
        token.set(exchange.getRequestHeaders().getFirst("X-Ops-Token"));
        operator.set(exchange.getRequestHeaders().getFirst("X-Operator"));
        requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        byte[] data = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(status, data.length);
        try (var out = exchange.getResponseBody()) { out.write(data); }
        exchange.close();
    }

    @Test void allInternalOperationsForwardTokenAndReturnAcknowledgement() {
        server.createContext("/ai/index", e -> reply(e, 200, "application/json", "{\"success\":true}"));
        server.createContext("/ai/index/delete", e -> reply(e, 200, "application/json", "{\"success\":true}"));
        server.createContext("/ai/ops/kb/entries.csv", e -> reply(e, 200, "text/csv", "header\nrow\n"));
        server.createContext("/ai/health", e -> reply(e, 200, "application/json", "{\"status\":\"ok\",\"ready\":true}"));
        assertTrue(client.indexGoods(17L, "title"));
        assertNull(upgradeHeader.get(), "Uvicorn HTTP/1.1 must not receive an h2c upgrade");
        assertEquals("internal-test-secret-at-least-32-chars", token.get());
        assertTrue(client.removeIndexGoods(17L));
        assertTrue(requestBody.get().contains("17"));
        assertEquals("header\nrow\n", new String(client.bytes("/ai/ops/kb/entries.csv"), StandardCharsets.UTF_8));
        assertEquals("internal-test-secret-at-least-32-chars", token.get());
        assertTrue(client.health().getBooleanValue("ready"));
    }

    @Test void healthCoalescesCallsAndBrieflyCachesSuccessAndFailure() throws Exception {
        var probes=new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/ai/health", exchange -> {
            probes.incrementAndGet();
            reply(exchange, 200, "application/json", "{\"status\":\"ok\",\"ready\":true}");
        });
        var pool=java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            var callers=new java.util.ArrayList<java.util.concurrent.Future<Boolean>>();
            for(int i=0;i<16;i++) callers.add(pool.submit(() -> client.health().getBooleanValue("ready")));
            for(var call:callers) assertTrue(call.get(8,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(1,probes.get());
        } finally {pool.shutdownNow();}
        server.removeContext("/ai/health");
        server.createContext("/ai/health", exchange -> {
            probes.incrementAndGet();
            reply(exchange,503,"application/json","{}");
        });
        try(var failed=new AutoCloseableClient(new AiClient("http://127.0.0.1:"+server.getAddress().getPort(),
                "internal-test-secret-at-least-32-chars"))) {
            assertNull(failed.client.health());assertNull(failed.client.health());
            assertEquals(2,probes.get(),"Failure must not stampede upstream");
        }
    }
    @Test void noConfiguredTokenFailsClosedAndUpstreamErrorIsSanitized() {
        server.createContext("/ai/ops/kb/entries", e -> reply(e, 429, "application/json", "{\"detail\":\"private:8000\\npassword\"}"));
        AiClient.RequestFailure failure = assertThrows(AiClient.RequestFailure.class,
                () -> client.json(HttpMethod.GET, "/ai/ops/kb/entries", null));
        assertEquals(429, failure.getStatus());
        assertFalse(failure.getMessage().contains("private"));
        assertFalse(failure.getMessage().contains("password"));
        try (var ignored = new AutoCloseableClient(new AiClient("http://127.0.0.1:" + server.getAddress().getPort(), ""))) {
            assertNull(ignored.client.health());
            assertFalse(ignored.client.indexGoods(5L, "forbidden"));
        }
    }

    @Test void knowledgeConflictRemains409WithoutForwardingUpstreamError() {
        server.createContext("/ai/ops/kb/entries", e -> reply(e, 409, "application/json", "{\"detail\":\"private:8000 password\"}"));
        var conflict = assertThrows(AiClient.RequestFailure.class,
                () -> client.json(HttpMethod.POST, "/ai/ops/kb/entries", Map.of("id", "original")));
        assertEquals(409, conflict.getStatus());
        assertFalse(conflict.getMessage().contains("private"));
    }

    private record AutoCloseableClient(AiClient client) implements AutoCloseable {
        @Override public void close() { client.close(); }
    }

    @Test void streamUsesTrustedOperatorAndReportsTruncationWithoutLeakingUpstream() {
        server.createContext("/ai/chat/stream", e -> reply(e, 200, "text/event-stream",
                "data: {\"event\":\"delta\",\"text\":\"half\"}\n\n"));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        client.streamChat(Map.of("question", "test"), 42L, false, out);
        assertEquals("42", operator.get());
        assertEquals("internal-test-secret-at-least-32-chars", token.get());
        assertTrue(out.toString(StandardCharsets.UTF_8).contains("\"event\":\"error\""));
        assertFalse(out.toString(StandardCharsets.UTF_8).contains("\"event\":\"done\""));
    }

    @Test void handlesMultilineAndCrLfTerminalEvents() throws IOException {
        String response = "event: delta\r\ndata: {\"text\":\r\ndata: \"你好\"}\r\n\r\n"
                + "data: {\"event\":\"done\",\"mode\":\"extractive\",\"answer\":\"你好\"}\r\n\r\n";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        AiClient.forwardStream(new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8)), out,
                System.nanoTime() + 5_000_000_000L, false);
        String forwarded = out.toString(StandardCharsets.UTF_8);
        assertTrue(forwarded.contains("\"event\":\"delta\""));
        assertTrue(forwarded.contains("\"event\":\"done\""));
        assertTrue(forwarded.contains("你好"));
    }

    @Test void refusesPersonalStreamWithoutConfirmedPrivateRoute() {
        String response = "data: {\"event\":\"meta\",\"personal\":false}\n\n"
                + "data: {\"event\":\"delta\",\"text\":\"generic KB\"}\n\n";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertThrows(IOException.class, () -> AiClient.forwardStream(
                new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8)), out,
                System.nanoTime() + 5_000_000_000L, true));
        assertEquals(0, out.size());
    }

    @Test void rejectsRedirectRatherThanForwardingInternalSecret() {
        server.createContext("/ai/health", exchange -> {
            exchange.getResponseHeaders().set("Location", "/escape");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/escape", e -> reply(e, 200, "application/json", "{\"status\":\"ok\"}"));
        assertNull(client.health());
        assertNull(token.get());
    }
}
