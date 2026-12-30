package com.example.demo.auth;

import com.alibaba.fastjson2.JSON;
import com.example.demo.controller.AiController;
import com.example.demo.mapper.GoodsMapper;
import com.example.demo.service.AiClient;
import com.example.demo.service.AiIndexRebuildService;
import com.example.demo.service.PersonalAiContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KnowledgeOperationsTest {
    private final AiClient ai = mock(AiClient.class);
    private final AiController controller = new AiController(ai, mock(GoodsMapper.class),
            mock(PersonalAiContext.class), mock(AiIndexRebuildService.class));
    private static Map<String, Object> fields() {
        return Map.of("shard", "faq", "title", "知识测试", "content", "内容");
    }

    @AfterEach void clear() { AuthContext.clear(); }

    @Test void nonAdminCannotCreateOrUpdateEvenWithBodyIdentity() {
        var body = new LinkedHashMap<>(fields());
        body.put("id", "original");
        assertEquals(403, assertThrows(AiClient.RequestFailure.class, () -> controller.kbCreate(body)).getStatus());
        AuthContext.set(new AuthUser(88L, "user"));
        assertEquals(403, assertThrows(AiClient.RequestFailure.class, () -> controller.kbUpdate("original", body)).getStatus());
        verifyNoInteractions(ai);
    }

    @Test void updateRejectsMismatchedMissingOrUnsafeIdentityBeforeGateway() {
        AuthContext.set(new AuthUser(88L, "admin"));
        var body = new LinkedHashMap<>(fields());
        body.put("id", "replacement");
        assertEquals(400, assertThrows(AiClient.RequestFailure.class, () -> controller.kbUpdate("original", body)).getStatus());
        body.put("id", null);
        assertEquals(400, assertThrows(AiClient.RequestFailure.class, () -> controller.kbUpdate("original", body)).getStatus());
        body.remove("id");
        assertEquals(400, assertThrows(AiClient.RequestFailure.class, () -> controller.kbUpdate("../other", body)).getStatus());
        body.remove("shard");
        assertEquals(400, assertThrows(AiClient.RequestFailure.class, () -> controller.kbUpdate("original", body)).getStatus());
        verifyNoInteractions(ai);
    }

    @Test void existingPathAndExplicitMethodOnlyForwardAllowedFieldsWithoutErasingMetadata() {
        AuthContext.set(new AuthUser(88L, "admin"));
        var body = new LinkedHashMap<>(fields());
        body.put("id", "original");
        body.put("operator", "forged");
        body.put("tags", List.of("明确修改"));
        when(ai.json(eq(HttpMethod.PUT), eq("/ai/ops/kb/entries/original"), any()))
          .thenReturn(JSON.parseObject("{\"success\":true,\"created\":false}"));
        assertEquals(200, controller.kbUpdate("original", body).getStatusCode().value());
        Map<String, Object> expected = new LinkedHashMap<>(fields());
        expected.put("id", "original");
        expected.put("tags", List.of("明确修改"));
        verify(ai).json(HttpMethod.PUT, "/ai/ops/kb/entries/original", expected);
        verifyNoMoreInteractions(ai);
    }

    @Test void createConflictAndMissingEditAreActionableFailures() {
        AuthContext.set(new AuthUser(88L, "admin"));
        when(ai.json(eq(HttpMethod.POST), eq("/ai/ops/kb/entries"), any()))
            .thenThrow(new AiClient.RequestFailure(409, "generic conflict"));
        when(ai.json(eq(HttpMethod.PUT), eq("/ai/ops/kb/entries/original"), any()))
            .thenThrow(new AiClient.RequestFailure(404, "generic missing"));
        var collision = assertThrows(AiClient.RequestFailure.class, () -> controller.kbCreate(fields()));
        assertEquals(409, collision.getStatus());
        assertTrue(collision.getMessage().contains("ID 已存在"));
        var missing = assertThrows(AiClient.RequestFailure.class, () -> controller.kbUpdate("original", fields()));
        assertEquals(404, missing.getStatus());
        assertTrue(missing.getMessage().contains("已不存在"));
    }
}
