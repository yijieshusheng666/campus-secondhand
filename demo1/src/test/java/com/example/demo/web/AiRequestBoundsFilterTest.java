package com.example.demo.web;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class AiRequestBoundsFilterTest {
    @Test void rejectsOversizedChunkedBodyBeforeMvcDeserialization() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/ai/chat") {
            @Override public long getContentLengthLong() { return -1; }
        };
        request.setContent(new byte[64 * 1024 + 1]);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean called = new AtomicBoolean();
        new AiRequestBoundsFilter().doFilter(request, response, (req, resp) -> called.set(true));
        assertEquals(413, response.getStatus());
        assertFalse(called.get());
    }

    @Test void knowledgePutRetainsPreDeserializationBodyLimit() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/api/ai/ops/kb/entries/original") {
            @Override public long getContentLengthLong() { return -1; }
        };
        request.setContent(new byte[64 * 1024 + 1]);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean called = new AtomicBoolean();
        new AiRequestBoundsFilter().doFilter(request, response, (req, resp) -> called.set(true));
        assertEquals(413, response.getStatus());
        assertFalse(called.get());
    }

    @Test void validBodyRemainsReadableByMvc() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/ai/chat");
        byte[] body = "{\"question\":\"你好\"}".getBytes(StandardCharsets.UTF_8);
        request.setContent(body);
        MockHttpServletResponse response = new MockHttpServletResponse();
        new AiRequestBoundsFilter().doFilter(request, response, (req, resp) ->
                assertArrayEquals(body, req.getInputStream().readAllBytes()));
        assertEquals(200, response.getStatus());
    }
}
