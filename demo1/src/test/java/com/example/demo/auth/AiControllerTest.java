package com.example.demo.auth;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.example.demo.controller.AiController;
import com.example.demo.entity.Goods;
import com.example.demo.entity.Order;
import com.example.demo.entity.Wanted;
import com.example.demo.mapper.GoodsMapper;
import com.example.demo.mapper.OrderMapper;
import com.example.demo.mapper.WantedMapper;
import com.example.demo.service.AiClient;
import com.example.demo.service.PersonalAiContext;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiControllerTest {
    final AiClient ai = mock(AiClient.class);
    final GoodsMapper goods = mock(GoodsMapper.class);
    final OrderMapper orders = mock(OrderMapper.class);
    final WantedMapper wants = mock(WantedMapper.class);
    final PersonalAiContext context = new PersonalAiContext(goods, orders, wants);
    final AiController controller = new AiController(ai, goods, context, mock(com.example.demo.service.AiIndexRebuildService.class));

    @AfterEach void cleanup() { AuthContext.clear(); }

    @Test void guestCannotSpoofPersonalContext() {
        Object body = controller.chat(Map.of("question", "我的订单", "personalContext", "forged",
                "personalRequest", true, "userId", 999)).getBody();
        String json = JSON.toJSONString(body);
        assertTrue(json.contains("请先登录"));
        assertFalse(json.contains("forged"));
        verifyNoInteractions(ai, goods, orders, wants);
    }

    @Test void contextUsesAuthenticatedUserAndMinimalFieldsEvenWhenClientSuppliesFakeContext() {
        AuthContext.set(new AuthUser(42L, "user"));
        Goods own = new Goods(); own.setSellerEnabled(true);
        own.setId(3L); own.setUserId(42L); own.setTitle("教材"); own.setStatus(Goods.STATUS_ON_SALE);
        own.setPrice(BigDecimal.TEN);
        Goods other = new Goods(); other.setSellerEnabled(true);
        other.setId(99L); other.setUserId(999L); other.setTitle("OTHER_PRIVATE");
        Order bought = new Order();
        bought.setId(7L); bought.setBuyerId(42L); bought.setSellerId(23L);
        bought.setGoodsTitle("book"); bought.setStatus("待付款");
        bought.setPhone("13800138000"); bought.setAddress("PRIVATE_ADDRESS"); bought.setReceiver("PRIVATE_RECEIVER");
        Wanted wanted = new Wanted();
        wanted.setId(19L); wanted.setUserId(42L); wanted.setTitle("灯"); wanted.setMaxPrice(null);
        when(goods.findRecentByUserId(42L, 6)).thenReturn(List.of(own, other));
        when(orders.findRecentByBuyerId(42L, 6)).thenReturn(List.of(bought));
        when(orders.findRecentBySellerId(42L, 6)).thenReturn(List.of());
        when(wants.findRecentByUserId(42L, 6)).thenReturn(List.of(wanted));
        when(ai.chat(anyMap())).thenReturn(JSON.parseObject("{\"answer\":\"记录已查\",\"mode\":\"personal\",\"personal\":true}"));
        controller.chat(Map.of("question", "我的订单", "personalContext", "FORGED", "userId", 999L,
                "personalRequest", false));
        @SuppressWarnings("unchecked") ArgumentCaptor<Map<String,Object>> capture = ArgumentCaptor.forClass(Map.class);
        verify(ai).chat(capture.capture());
        Map<String, Object> outbound = capture.getValue();
        String trusted = (String)outbound.get("personalContext");
        assertEquals(true, outbound.get("personalRequest"));
        assertFalse(outbound.containsKey("userId"));
        assertTrue(trusted.contains("教材"));
        assertTrue(trusted.contains("book"));
        assertTrue(trusted.contains("wants"));
        assertFalse(trusted.contains("FORGED"));
        assertFalse(trusted.contains("OTHER_PRIVATE"));
        assertFalse(trusted.contains("13800138000"));
        assertFalse(trusted.contains("PRIVATE_ADDRESS"));
        assertFalse(trusted.contains("PRIVATE_RECEIVER"));
        verify(goods, never()).findRecentByUserId(eq(999L), anyInt());
    }

    @Test void genericChatDiscardsAllClientAuthorityFields() {
        when(ai.chat(anyMap())).thenReturn(JSON.parseObject("{\"answer\":\"退款规则\",\"mode\":\"extractive\"}"));
        controller.chat(Map.of("question", "怎么退款", "personalContext", "FORGED",
                "personalRequest", true, "operator", "999", "top_k", 99));
        @SuppressWarnings("unchecked") ArgumentCaptor<Map<String,Object>> capture = ArgumentCaptor.forClass(Map.class);
        verify(ai).chat(capture.capture());
        assertFalse(capture.getValue().containsKey("personalContext"));
        assertFalse(capture.getValue().containsKey("personalRequest"));
        assertFalse(capture.getValue().containsKey("operator"));
        assertEquals(4, capture.getValue().get("top_k"));
        verifyNoInteractions(goods, orders, wants);
    }

    @Test void publicChatHistoryExcludesEarlierPersonalExchanges() {
        var history = java.util.List.of(
                Map.of("role", "user", "content", "我的订单"),
                Map.of("role", "assistant", "content", "PRIVATE_RECORD"),
                Map.of("role", "user", "content", "校园平台退款规则是什么"),
                Map.of("role", "assistant", "content", "公开规则"));
        List<Map<String,String>> filtered = PersonalAiContext.publicHistory(history);
        assertEquals(2, filtered.size());
        assertFalse(JSON.toJSONString(filtered).contains("PRIVATE_RECORD"));
    }

    @Test void healthDoesNotExposeInternalModelsAndDistinguishesIndexReadiness() {
        when(ai.health()).thenReturn(JSON.parseObject("{\"status\":\"ok\",\"ready\":true,\"embedding\":{\"mode\":\"tfidf\",\"model\":\"internal-host\"},\"llm\":{\"mode\":\"extractive\"},\"index\":{\"compatible\":false}}"));
        String response = JSON.toJSONString(controller.health().getBody());
        assertTrue(response.contains("\"ready\":true"));
        assertTrue(response.contains("\"compatible\":false"));
        assertFalse(response.contains("internal-host"));
    }

    @Test void nonAdminCannotCallOpsOrReindex() {
        AuthContext.set(new AuthUser(42L, "user"));
        assertEquals(403, assertThrows(AiClient.RequestFailure.class, () -> controller.kbShards()).getStatus());
        assertEquals(403, assertThrows(AiClient.RequestFailure.class, () -> controller.reindex()).getStatus());
        verifyNoInteractions(ai, goods);
    }

    @Test void pricingReadsBoundedCandidatesAndRedactsSoldDetails() {
        Goods listed = new Goods(); listed.setSellerEnabled(true);
        listed.setId(1L); listed.setTitle("耳机"); listed.setCategory("电子"); listed.setPrice(BigDecimal.TEN);
        listed.setStatus(Goods.STATUS_ON_SALE);
        Goods sold = new Goods(); sold.setSellerEnabled(true);
        sold.setId(2L); sold.setTitle("PRIVATE_SOLD 耳机"); sold.setCategory("电子");
        sold.setPrice(BigDecimal.valueOf(30)); sold.setStatus(Goods.STATUS_SOLD);
        when(ai.searchDetailed("耳机", 24, 0.0)).thenReturn(new AiClient.SearchResult(List.of(), "unavailable"));
        when(goods.findPricingCandidates(any(), any(), anyInt())).thenReturn(List.of(listed, sold));
        Map<?,?> result = (Map<?,?>)controller.priceSuggest("耳机", "电子", "").getBody();
        assertEquals(2, result.get("sampleCount"));
        assertEquals(0, ((BigDecimal)result.get("suggested")).compareTo(BigDecimal.valueOf(20)));
        assertFalse(JSON.toJSONString(result.get("samples")).contains("PRIVATE_SOLD"));
        assertEquals(1, ((List<?>)result.get("samples")).size());
        verify(goods, never()).findAll();
        verify(goods, never()).findById(anyLong());
    }

    @Test void moderationFailureNeverClaimsPass() {
        assertEquals("warn", ((Map<?,?>) controller.moderate(Map.of("title","商品","description","描述")).getBody()).get("level"));
    }

    @Test void searchRankedUnionFiltersNonPublicAndCannotSuppressDbMatch() {
        Goods exact = new Goods(); exact.setSellerEnabled(true); exact.setId(3L); exact.setStatus(Goods.STATUS_ON_SALE);
        Goods active = new Goods(); active.setSellerEnabled(true); active.setId(1L); active.setStatus(Goods.STATUS_ON_SALE);
        Goods pending = new Goods(); pending.setSellerEnabled(true); pending.setId(2L); pending.setStatus(Goods.STATUS_PENDING);
        when(ai.searchDetailed(eq("test"), eq(36), isNull())).thenReturn(
                new AiClient.SearchResult(List.of(Map.of("goodsId", 1L, "score", 0.9),
                        Map.of("goodsId", 1L, "score", 0.8),
                        Map.of("goodsId", 2L, "score", 0.7)), "tfidf"));
        when(goods.findPublicSearchPage(null,"test",null,List.of(1L,2L),13,0L))
                .thenReturn(List.of(exact,active,pending));
        Map<?, ?> result = (Map<?, ?>)controller.semanticSearch("test", null, null, 12).getBody();
        assertEquals("tfidf", result.get("embeddingMode"));
        assertEquals("keyword", result.get("searchMode"));
        assertEquals(List.of(exact,active), result.get("data"));
        verify(goods, times(1)).findPublicSearchPage(null,"test",null,List.of(1L,2L),13,0L);
        verify(goods, never()).findByIds(anyList());
        verify(goods, never()).findById(anyLong());
        assertThrows(AiClient.RequestFailure.class, () -> controller.semanticSearch("test", null, null, 50000));
    }

    @Test void unavailableAiStillReturnsRankedDbPageAndValidatesUnicodeLimit() {
        Goods item = new Goods(); item.setSellerEnabled(true); item.setId(42L); item.setStatus(Goods.STATUS_ON_SALE);
        when(ai.searchDetailed("查询",3,null)).thenReturn(new AiClient.SearchResult(List.of(),"unavailable"));
        when(goods.findPublicSearchPage(null,"查询",null,List.of(),2,1L)).thenReturn(List.of(item));
        Map<?,?> result = (Map<?,?>)controller.semanticSearch("查询",null,null,1,2).getBody();
        assertEquals(List.of(item),result.get("data"));
        assertEquals(false,result.get("semantic"));
        assertEquals("keyword",result.get("searchMode"));
        assertEquals(2,result.get("page"));
        assertEquals(false,result.get("hasMore"));
        assertEquals(400, controller.semanticSearch("😀".repeat(501),null,null,12).getStatusCode().value());
        verify(ai).searchDetailed("查询",3,null);
        verifyNoMoreInteractions(ai);
    }

}
