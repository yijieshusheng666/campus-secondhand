package com.example.demo.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.example.demo.auth.AuthContext;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Internal AI gateway: no client-supplied authentication/operator value leaves this service. */
@Component
public class AiClient {
    private static final Logger log = LoggerFactory.getLogger(AiClient.class);
    public static final int MAX_JSON_BYTES = 8 * 1024 * 1024;
    private final Object indexMutationLock = new Object();
    private final Object healthLock = new Object();
    private record HealthSnapshot(JSONObject response, long deadline) { }
    private volatile HealthSnapshot healthSnapshot;
    private static final int MAX_CSV_BYTES = 16 * 1024 * 1024;
    private static final int MAX_EVENT_CHARS = 128 * 1024;
    private static final int MAX_STREAM_CHARS = 2 * 1024 * 1024;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration JSON_TIMEOUT = Duration.ofSeconds(25);
    private static final Duration STREAM_TIMEOUT = Duration.ofSeconds(120);

    private final HttpClient client;
    private final ScheduledExecutorService deadlines = Executors.newScheduledThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "ai-body-deadline");
        thread.setDaemon(true);
        return thread;
    });
    private final String baseUrl;
    private final String opsToken;

    public AiClient(@Value("${ai.service.url:http://localhost:8000}") String baseUrl,
                    @Value("${ai.ops.token:}") String opsToken) {
        URI base = URI.create(baseUrl);
        if (!List.of("http", "https").contains(base.getScheme()) || base.getHost() == null
                || base.getRawUserInfo() != null || base.getRawQuery() != null || base.getRawFragment() != null
                || !(base.getPath().isEmpty() || "/".equals(base.getPath()))) {
            throw new IllegalArgumentException("AI service URL must be an HTTP(S) origin");
        }
        this.baseUrl = baseUrl.replaceFirst("/+$", "");
        this.opsToken = opsToken == null ? "" : opsToken.trim();
        // Never allow an upstream redirect to forward the internal credential elsewhere.
        // The internal Uvicorn endpoint serves HTTP/1.1. Cleartext h2c upgrade can
        // make Uvicorn reject a POST body after its upgrade attempt; negotiate no upgrade.
        this.client = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT)
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @PreDestroy
    public void close() { deadlines.shutdownNow(); }

    /** Sanitized failure; raw upstream error bodies must never be forwarded. */
    public static final class RequestFailure extends RuntimeException {
        private final int status;
        public RequestFailure(int status, String message) { super(message); this.status = status; }
        public int getStatus() { return status; }
    }

    private static RequestFailure statusFailure(int status) {
        return switch (status) {
            case 400, 422 -> new RequestFailure(400, "AI 请求参数不符合要求");
            case 404 -> new RequestFailure(404, "所请求的 AI 资源不存在");
            case 409 -> new RequestFailure(409, "AI 资源冲突，请刷新后重试");
            case 413 -> new RequestFailure(413, "AI 请求内容过大");
            case 429 -> new RequestFailure(429, "AI 服务调用过于频繁，请稍后再试");
            case 503 -> new RequestFailure(503, "AI 服务暂不可用");
            default -> new RequestFailure(502, "AI 服务暂不可用");
        };
    }

    private HttpRequest request(String method, String path, Object body, Long operator,
                                Duration timeout, String accept) {
        // Only paths constructed in this process are allowed. Controller validates/escapes query parts.
        if (!path.startsWith("/ai/") || opsToken.length() < 32) {
            throw new RequestFailure(503, "AI 服务暂不可用");
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(timeout).header("Accept", accept).header("X-Ops-Token", opsToken);
        if (operator != null && operator > 0) builder.header("X-Operator", operator.toString());
        if (body == null) return builder.method(method, HttpRequest.BodyPublishers.noBody()).build();
        byte[] payload = JSON.toJSONString(body).getBytes(StandardCharsets.UTF_8);
        if (payload.length > MAX_JSON_BYTES) throw new RequestFailure(413, "AI 请求内容过大");
        return builder.header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofByteArray(payload)).build();
    }

    /** BodyHandlers.ofInputStream completes after headers. A deadline also closes a stalled
     * or trickling response body. */
    private HttpResponse<InputStream> send(HttpRequest request) throws IOException, InterruptedException {
        return client.send(request, HttpResponse.BodyHandlers.ofInputStream());
    }

    private byte[] read(String method, String path, Object body, Long operator, int limit, Duration timeout,
                        String accept) {
        long deadline = System.nanoTime() + timeout.toNanos();
        AtomicReference<InputStream> live = new AtomicReference<>();
        ScheduledFuture<?> watchdog = deadlines.schedule(() -> closeQuietly(live.get()),
                timeout.toMillis(), TimeUnit.MILLISECONDS);
        try {
            HttpResponse<InputStream> response = send(request(method, path, body, operator, timeout, accept));
            try (InputStream stream = response.body()) {
                live.set(stream);
                if (System.nanoTime() >= deadline) throw new IOException("AI deadline exceeded");
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    throw statusFailure(response.statusCode());
                }
                byte[] bytes = stream.readNBytes(limit + 1);
                if (bytes.length > limit || System.nanoTime() >= deadline) {
                    throw new IOException("AI response limit exceeded");
                }
                return bytes;
            }
        } catch (RequestFailure e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RequestFailure(503, "AI 服务暂不可用");
        } catch (IOException | RuntimeException e) {
            log.warn("AI upstream request failed: {}", e.getClass().getSimpleName());
            throw new RequestFailure(503, "AI 服务暂不可用");
        } finally {
            watchdog.cancel(false);
            live.set(null);
        }
    }

    private static void closeQuietly(InputStream stream) {
        if (stream != null) try { stream.close(); } catch (IOException ignored) { }
    }

    private JSONObject invoke(String method, String path, Object body, Duration timeout) {
        byte[] data = read(method, path, body, AuthContext.userIdOrNull(), MAX_JSON_BYTES,
                timeout, "application/json");
        try {
            JSONObject response = JSON.parseObject(new String(data, StandardCharsets.UTF_8));
            if (response == null) throw new IllegalArgumentException();
            return response;
        } catch (RuntimeException e) {
            throw new RequestFailure(502, "AI 服务响应无效");
        }
    }

    private JSONObject post(String path, Object body) {
        return invoke("POST", path, body, JSON_TIMEOUT);
    }

    /** Probe authenticated endpoint: public /health cannot detect credential mismatch.
     * This contains only service readiness, never user state. Cache even failure
     * briefly and coalesce concurrent misses, preventing an upstream stampede. */
    public JSONObject health() {
        HealthSnapshot cached=healthSnapshot;
        if(cached!=null && System.nanoTime()-cached.deadline()<0) return cached.response();
        synchronized(healthLock) {
            cached=healthSnapshot;
            if(cached!=null && System.nanoTime()-cached.deadline()<0) return cached.response();
            JSONObject response=null;
            try {
                response=invoke("GET", "/ai/health", null, Duration.ofSeconds(4));
            } catch (RequestFailure e) {
                // An unavailable probe must not retain a previous success.
            }
            boolean ready=response!=null && "ok".equals(response.getString("status")) &&
                    Boolean.TRUE.equals(response.getBoolean("ready"));
            long ttl=Duration.ofSeconds(ready?15:5).toNanos();
            healthSnapshot=new HealthSnapshot(response,System.nanoTime()+ttl);
            return response;
        }
    }

    public List<Map<String, Object>> search(String query, int topK) {
        return search(query, topK, null);
    }

    /** Search degrades to bounded SQL candidates if upstream unavailable. */
    public List<Map<String, Object>> search(String query, int topK, Double minScore) {
        return searchDetailed(query, topK, minScore).hits();
    }

    public record SearchResult(List<Map<String, Object>> hits, String mode) { }

    public SearchResult searchDetailed(String query, int topK, Double minScore) {
        if (query == null || query.isBlank()) return new SearchResult(List.of(), "unavailable");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query);
        body.put("top_k", Math.min(100, Math.max(1, topK)));
        if (minScore != null) body.put("min_score", minScore);
        List<Map<String, Object>> results = new ArrayList<>();
        String mode = "unavailable";
        try {
            JSONObject resp = post("/ai/search", body);
            mode = resp.getString("mode");
            if (!"tfidf".equals(mode) && !"vector".equals(mode)) mode = "unknown";
            JSONArray arr = resp.getJSONArray("results");
            if (arr == null) return new SearchResult(results, mode);
            for (int i = 0; i < Math.min(arr.size(), 100); i++) {
                JSONObject item = arr.getJSONObject(i);
                Long id = item == null ? null : item.getLong("goodsId");
                Double score = item == null ? null : item.getDouble("score");
                if (id != null && id > 0 && score != null && Double.isFinite(score) && score >= 0 && score <= 1.0001) {
                    results.add(Map.of("goodsId", id, "score", score));
                }
            }
        } catch (RuntimeException e) {
            log.debug("AI search unavailable; SQL fallback");
        }
        return new SearchResult(results, mode);
    }

    /** Serialize full rebuild vs. durable incremental outbox in the supported single JVM topology.
     * Callers lock this before fetching current DB state, and never hold an open DB transaction
     * during external AI calls. Multi-instance deployment needs a shared/distributed coordinator. */
    public Object indexMutationLock() { return indexMutationLock; }

    /** Return acknowledgement so the DB outbox can retry idempotently. */
    public boolean indexGoods(Long goodsId, String text) {
        synchronized (indexMutationLock) {
            try {
                return Boolean.TRUE.equals(post("/ai/index", Map.of("items",
                        List.of(Map.of("goodsId", goodsId, "text", text)))).getBoolean("success"));
            } catch (RuntimeException e) {
                log.warn("AI index update unavailable; goodsId={}", goodsId);
                return false;
            }
        }
    }

    public boolean removeIndexGoods(Long goodsId) {
        synchronized (indexMutationLock) {
            try {
                return Boolean.TRUE.equals(post("/ai/index/delete",
                        Map.of("goodsIds", List.of(goodsId))).getBoolean("success"));
            } catch (RuntimeException e) {
                log.warn("AI index delete unavailable; goodsId={}", goodsId);
                return false;
            }
        }
    }

    public boolean rebuildIndex(List<Map<String, Object>> items) {
        synchronized (indexMutationLock) {
            try {
                return Boolean.TRUE.equals(invoke("POST", "/ai/index/rebuild", Map.of("items", items),
                        Duration.ofSeconds(90)).getBoolean("success"));
            } catch (RuntimeException e) {
                log.warn("AI index rebuild unsuccessful");
                return false;
            }
        }
    }

    public JSONObject chat(Map<String, Object> body) {
        return post("/ai/chat", body);
    }

    public JSONObject summarize(List<Map<String, String>> messages, String goodsTitle, BigDecimal goodsPrice) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("messages", messages);
        body.put("goodsTitle", goodsTitle);
        if (goodsPrice != null) body.put("goodsPrice", goodsPrice);
        return post("/ai/summarize", body);
    }

    public JSONObject negotiate(String goodsTitle, BigDecimal goodsPrice, String description) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("goodsTitle", goodsTitle);
        body.put("description", description);
        if (goodsPrice != null) body.put("goodsPrice", goodsPrice);
        return post("/ai/negotiate", body);
    }

    /** Failure returns null; independent local rules + human approval always apply. */
    public JSONObject moderate(String title, String description) {
        try {
            JSONObject response = post("/ai/moderate", Map.of(
                    "title", title == null ? "" : title,
                    "description", description == null ? "" : description));
            if (!List.of("ok", "warn", "block").contains(response.getString("level"))) return null;
            return response;
        } catch (RuntimeException e) {
            log.warn("AI moderation unavailable; requires manual review");
            return null;
        }
    }

    public JSONObject vision(String imageBase64, String mime) {
        return invoke("POST", "/ai/vision", Map.of("image", imageBase64, "mime", mime), Duration.ofSeconds(60));
    }

    public JSONObject json(HttpMethod method, String path, Object body) {
        Duration timeout = path.startsWith("/ai/ops/kb/reindex") ? Duration.ofSeconds(90) : JSON_TIMEOUT;
        return invoke(method.name(), path, body, timeout);
    }

    public byte[] bytes(String path) {
        return read("GET", path, null, AuthContext.userIdOrNull(), MAX_CSV_BYTES,
                JSON_TIMEOUT, "text/csv");
    }

    /** Relay complete events; malformed, oversized or truncated responses never become success. */
    public void streamChat(Map<String, Object> body, Long operator, boolean personal, OutputStream out) {
        long deadline = System.nanoTime() + STREAM_TIMEOUT.toNanos();
        AtomicReference<InputStream> live = new AtomicReference<>();
        ScheduledFuture<?> watchdog = deadlines.schedule(() -> closeQuietly(live.get()),
                STREAM_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        try {
            HttpResponse<InputStream> response = send(request("POST", "/ai/chat/stream", body,
                    operator, STREAM_TIMEOUT, "text/event-stream"));
            try (InputStream stream = response.body()) {
                live.set(stream);
                if (System.nanoTime() >= deadline) throw new IOException("AI deadline exceeded");
                if (response.statusCode() != 200) throw statusFailure(response.statusCode());
                String type = response.headers().firstValue("Content-Type").orElse("");
                if (!type.toLowerCase(java.util.Locale.ROOT).startsWith("text/event-stream")) {
                    throw new IOException("AI stream content type invalid");
                }
                forwardStream(stream, out, deadline, personal);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            safeStreamError(out, personal, 503);
        } catch (RequestFailure e) {
            safeStreamError(out, personal, e.getStatus());
        } catch (IOException | RuntimeException e) {
            log.warn("AI stream ended unexpectedly: {}", e.getClass().getSimpleName());
            safeStreamError(out, personal, 503);
        } finally {
            watchdog.cancel(false);
            live.set(null);
        }
    }

    /** Bounded SSE line reader prevents an endless oversized line. */
    private static String boundedLine(BufferedReader reader, long deadline) throws IOException {
        StringBuilder line = new StringBuilder();
        int ch;
        while ((ch = reader.read()) != -1) {
            if (System.nanoTime() >= deadline) throw new IOException("AI stream deadline exceeded");
            if (ch == '\n') break;
            if (ch == '\r') {
                reader.mark(1);
                if (reader.read() != '\n') reader.reset();
                break;
            }
            if (line.length() >= MAX_EVENT_CHARS) throw new IOException("AI stream line too large");
            line.append((char) ch);
        }
        if (ch == -1 && line.isEmpty()) return null;
        return line.toString();
    }

    static void forwardStream(InputStream stream, OutputStream out, long deadline, boolean personal) throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            StringBuilder data = new StringBuilder();
            String eventName = "";
            int total = 0;
            boolean first = true;
            boolean confirmedPersonal = !personal;
            while ((line = boundedLine(reader, deadline)) != null) {
                if (first && line.startsWith("\uFEFF")) line = line.substring(1);
                first = false;
                total += line.length() + 1;
                if (total > MAX_STREAM_CHARS) throw new IOException("AI stream response too large");
                if (line.isEmpty()) {
                    if (data.isEmpty()) { eventName = ""; continue; }
                    JSONObject event;
                    try {
                        event = JSON.parseObject(data.toString());
                    } catch (RuntimeException e) {
                        throw new IOException("AI stream event malformed");
                    }
                    if (event == null) throw new IOException("AI stream event missing");
                    String kind = event.getString("event");
                    if (kind == null || kind.isBlank()) kind = eventName;
                    if (personal && "meta".equals(kind)) {
                        if (!Boolean.TRUE.equals(event.getBoolean("personal")))
                            throw new IOException("AI private stream did not confirm route");
                        confirmedPersonal = true;
                        event.put("sources", List.of());
                    }
                    if (personal && ("delta".equals(kind) || "done".equals(kind)) && !confirmedPersonal)
                        throw new IOException("AI private stream route unconfirmed");
                    if ("done".equals(kind)) {
                        String answer = event.getString("answer");
                        if (answer == null || answer.isBlank() || event.getString("mode") == null)
                            throw new IOException("AI stream terminal event incomplete");
                        if (personal) {
                            if (!Boolean.TRUE.equals(event.getBoolean("personal")) ||
                                    !List.of("personal", "refused", "unavailable", "personal_unavailable").contains(event.getString("mode")))
                                throw new IOException("AI private stream authority mismatch");
                            event.put("sources", List.of());
                        }
                    }
                    if (List.of("meta", "delta", "done", "error").contains(kind)) {
                        if ("error".equals(kind)) {
                            Map<String, Object> error = new LinkedHashMap<>();
                            error.put("event", "error");
                            error.put("personal", personal);
                            error.put("mode", personal ? "personal_unavailable" : "unavailable");
                            String substitute = event.getString("text");
                            if (confirmedPersonal && substitute != null && !substitute.isBlank()) error.put("text", substitute);
                            error.put("message", personal ? "个人记录暂无法读取，请到个人中心核对" : "AI 服务暂不可用");
                            writeEvent(out, error);
                        } else {
                            event.put("event", kind);
                            writeEvent(out, event);
                        }
                    }
                    if ("done".equals(kind)) return;
                    data.setLength(0);
                    eventName = "";
                } else if (line.startsWith("event:")) {
                    eventName = line.substring(6).stripLeading();
                } else if (line.startsWith("data:")) {
                    String value = line.substring(5);
                    if (value.startsWith(" ")) value = value.substring(1);
                    if (data.length() + value.length() + 1 > MAX_EVENT_CHARS) {
                        throw new IOException("AI stream event too large");
                    }
                    if (!data.isEmpty()) data.append('\n');
                    data.append(value);
                }
                // Ignore comments / unsupported SSE fields, not data.
            }
            throw new IOException("AI stream ended without terminal event");
        }
    }

    public static void writeEvent(OutputStream out, Map<String, ?> event) throws IOException {
        out.write(("data: " + JSON.toJSONString(event) + "\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    public static void safeStreamError(OutputStream out, boolean personal, int status) {
        try {
            writeEvent(out, Map.of(
                    "event", "error", "success", false, "available", false, "personal", personal,
                    "mode", personal ? "personal_unavailable" : "unavailable",
                    "status", status,
                    "message", status == 429 ? "AI 服务调用过于频繁，请稍后再试" :
                            personal ? "个人记录暂无法读取，请到个人中心核对" : "AI 服务暂不可用"));
        } catch (IOException ignored) {
            // Client disconnected. No second response.
        }
    }
}
