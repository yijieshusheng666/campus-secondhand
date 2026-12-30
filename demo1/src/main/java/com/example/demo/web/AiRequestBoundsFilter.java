package com.example.demo.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Semaphore;

/** Bound AI JSON bytes before deserialization, including chunked requests without Content-Length.
 * The ingress also imposes its own cap. This filter never consumes other endpoints' bodies. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 30)
public class AiRequestBoundsFilter extends OncePerRequestFilter {
    private static final int NORMAL = 64 * 1024;
    private static final int SUMMARY = 512 * 1024;
    private static final int IMPORT = 4 * 1024 * 1024;
    private static final int VISION = 8 * 1024 * 1024;
    private final Semaphore activeReaders = new Semaphore(12, true);

    static int cap(String path) {
        if ("/api/ai/vision".equals(path)) return VISION;
        if ("/api/ai/ops/kb/import".equals(path)) return IMPORT;
        if ("/api/ai/summarize".equals(path)) return SUMMARY;
        return NORMAL;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String path = request.getServletPath();
        if (path == null || path.isBlank()) path = request.getRequestURI().substring(request.getContextPath().length());
        // Path mapping in Spring may ignore matrix parameters; body cap must not be bypassed by them.
        path = path.replaceAll(";[^/]*", "");
        String method = request.getMethod();
        if (!("POST".equals(method) || "PUT".equals(method)) ||
                !(path.startsWith("/api/ai/") || "/api/recommend".equals(path))) {
            chain.doFilter(request, response);
            return;
        }
        int limit = cap(path);
        if (request.getContentLengthLong() > limit) {
            reject(response, 413, "AI 请求内容过大");
            return;
        }
        if (!activeReaders.tryAcquire()) {
            response.setHeader("Retry-After", "10");
            reject(response, 429, "AI 服务繁忙，请稍后再试");
            return;
        }
        try {
            byte[] data = request.getInputStream().readNBytes(limit + 1);
            if (data.length > limit) {
                reject(response, 413, "AI 请求内容过大");
                return;
            }
            chain.doFilter(new BufferedRequest(request, data), response);
        } finally {
            activeReaders.release();
        }
    }

    private static void reject(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().print("{\"success\":false,\"available\":false,\"message\":\"" + message + "\"}");
    }

    private static final class BufferedRequest extends HttpServletRequestWrapper {
        private final byte[] body;
        BufferedRequest(HttpServletRequest source, byte[] body) { super(source); this.body = body; }

        @Override public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override public int read() { return in.read(); }
                @Override public int read(byte[] b, int off, int len) { return in.read(b, off, len); }
                @Override public boolean isFinished() { return in.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException("Nonblocking request bodies are not used by MVC");
                }
            };
        }
        @Override public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
        @Override public int getContentLength() { return body.length; }
        @Override public long getContentLengthLong() { return body.length; }
    }
}
