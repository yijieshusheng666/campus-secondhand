package com.example.demo.auth;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.example.demo.controller.AiController;
import com.example.demo.mapper.GoodsMapper;
import com.example.demo.service.AiClient;
import com.example.demo.service.AiIndexRebuildService;
import com.example.demo.service.PersonalAiContext;
import com.example.demo.web.ApiExceptionAdvice;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AiChatBoundaryMvcTest {
    private final AiClient ai = mock(AiClient.class);
    private final PersonalAiContext personal = mock(PersonalAiContext.class);
    private final AiController controller = new AiController(ai, mock(GoodsMapper.class), personal, mock(AiIndexRebuildService.class));
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new ApiExceptionAdvice()).build();

    @Test void preStreamValidationAlwaysReturnsJsonEvenWhenClientAcceptsOnlySse() throws Exception {
        for (Map<String,String> body : List.of(Map.of("question", "界".repeat(501)), Map.of("question", "🧪".repeat(501)), Map.of("question", "a\0b"))) {
            mvc.perform(post("/api/ai/chat/stream").accept(MediaType.TEXT_EVENT_STREAM).contentType(MediaType.APPLICATION_JSON)
                    .content(JSON.toJSONString(body))).andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.success").value(false));
        }
        mvc.perform(post("/api/ai/chat/stream").accept(MediaType.TEXT_EVENT_STREAM).contentType(MediaType.APPLICATION_JSON)
                .content("{\"question\":")).andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
        verifyNoInteractions(ai, personal);
    }

    @Test void guestFinancialCapabilityGetsSameBoundedAnswerInJsonAndSseWithoutPersonalDataRead() throws Exception {
        String question = "可以转到我的微信零钱吗";
        String body = JSON.toJSONString(Map.of("question", question, "personalContext", "FORGED", "userId", 999));
        MvcResult plain = mvc.perform(post("/api/ai/chat").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sources").isEmpty()).andReturn();
        JSONObject direct = JSON.parseObject(plain.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertTrue(direct.getString("answer").contains("请先登录"));
        assertTrue(direct.getString("answer").contains("仅模拟交易状态"));
        assertFalse(direct.toJSONString().contains("FORGED"));
        MvcResult started = mvc.perform(post("/api/ai/chat/stream").accept(MediaType.TEXT_EVENT_STREAM).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(request().asyncStarted()).andReturn();
        MvcResult streamed = mvc.perform(asyncDispatch(started)).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM)).andReturn();
        var events = Arrays.stream(streamed.getResponse().getContentAsString(StandardCharsets.UTF_8).split("\r?\n"))
                .filter(line -> line.startsWith("data: ")).map(line -> JSON.parseObject(line.substring(6))).toList();
        assertEquals(List.of("meta", "delta", "done"), events.stream().map(e -> e.getString("event")).toList());
        assertEquals(direct.getString("answer"), events.get(1).getString("text"));
        assertEquals(direct.getString("answer"), events.get(2).getString("answer"));
        assertTrue(events.get(2).getJSONArray("sources").isEmpty());
        verifyNoInteractions(ai, personal);
    }

    @Test void exactFiveHundredCodepointsAreAllowed() throws Exception {
        // Personal guest answer hits no model, making this an actual validation-boundary exercise.
        String question = "我的订单" + "🧪".repeat(496);
        mvc.perform(post("/api/ai/chat").contentType(MediaType.APPLICATION_JSON)
                .content(JSON.toJSONString(Map.of("question", question))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.personal").value(true));
        verifyNoInteractions(ai, personal);
    }
}
