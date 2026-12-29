package com.example.demo.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONWriter;
import com.example.demo.entity.Goods;
import com.example.demo.entity.Order;
import com.example.demo.entity.Wanted;
import com.example.demo.mapper.GoodsMapper;
import com.example.demo.mapper.OrderMapper;
import com.example.demo.mapper.WantedMapper;
import org.springframework.stereotype.Service;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;

/** Build a minimal authenticated DB snapshot. No account identifiers, contact data, or
 * user-supplied context/role claims; no application entities are serialized directly. */
@Service
public class PersonalAiContext {
    private static final int ROWS = 5;
    private static final List<String> MARKERS = List.of("我的", "我卖", "我买", "我发布", "我求购",
            "我下过", "我在售", "我有几件", "我出了", "我赚", "我有多少",
            "我的东西", "我账号", "我账户", "我订单", "我商品", "我有几个", "my ", "my account", "my order");
    private final GoodsMapper goods;
    private final OrderMapper orders;
    private final WantedMapper wants;

    public PersonalAiContext(GoodsMapper goods, OrderMapper orders, WantedMapper wants) {
        this.goods = goods; this.orders = orders; this.wants = wants;
    }

    public static boolean isPersonal(String question, List<Map<String, String>> history) {
        String normalized = question == null ? "" : question.toLowerCase(Locale.ROOT);
        if (MARKERS.stream().anyMatch(normalized::contains)) return true;
        // A short contextual follow-up ("那几件呢") must not fall back to public KB.
        if (normalized.length() < 6 || List.of("那", "这个", "它", "刚才", "上面", "还有",
                "多少", "状态", "呢", "哪一", "几个").stream().anyMatch(normalized::contains)) {
            for (int i = history.size() - 1; i >= 0; i--) {
                Map<String, String> message = history.get(i);
                if ("user".equals(message.get("role"))) {
                    String previous = message.getOrDefault("content", "").toLowerCase(Locale.ROOT);
                    return MARKERS.stream().anyMatch(previous::contains);
                }
            }
        }
        return false;
    }

    public static List<Map<String, String>> publicHistory(List<Map<String, String>> history) {
        List<Map<String, String>> output = new java.util.ArrayList<>();
        List<Map<String, String>> previous = new java.util.ArrayList<>();
        boolean privateExchange = false;
        for (Map<String, String> message : history) {
            if ("user".equals(message.get("role"))) {
                privateExchange = isPersonal(message.getOrDefault("content", ""), previous);
            }
            if (!privateExchange) output.add(message);
            previous.add(message);
        }
        return List.copyOf(output);
    }

    public String snapshot(Long authenticatedUserId) {
        if (authenticatedUserId == null || authenticatedUserId <= 0) return "";
        List<Goods> ownGoods = goods.findRecentByUserId(authenticatedUserId, ROWS + 1);
        List<Order> bought = orders.findRecentByBuyerId(authenticatedUserId, ROWS + 1);
        List<Order> sold = orders.findRecentBySellerId(authenticatedUserId, ROWS + 1);
        List<Wanted> ownWants = wants.findRecentByUserId(authenticatedUserId, ROWS + 1);
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("goods", ownGoods.stream().filter(x -> authenticatedUserId.equals(x.getUserId())).limit(ROWS)
                .map(g -> row(g.getId(), "title", g.getTitle(), g.getStatus(), "price", g.getPrice())).toList());
        context.put("buyOrders", bought.stream().filter(x -> authenticatedUserId.equals(x.getBuyerId())).limit(ROWS)
                .map(o -> row(o.getId(), "goodsTitle", o.getGoodsTitle(), o.getStatus(), "goodsPrice", o.getGoodsPrice())).toList());
        context.put("sellOrders", sold.stream().filter(x -> authenticatedUserId.equals(x.getSellerId())).limit(ROWS)
                .map(o -> row(o.getId(), "goodsTitle", o.getGoodsTitle(), o.getStatus(), "goodsPrice", o.getGoodsPrice())).toList());
        context.put("wants", ownWants.stream().filter(x -> authenticatedUserId.equals(x.getUserId())).limit(ROWS)
                .map(w -> row(w.getId(), "title", w.getTitle(), w.getStatus(), "maxPrice", w.getMaxPrice())).toList());
        context.put("truncated", ownGoods.size() > ROWS || bought.size() > ROWS ||
                sold.size() > ROWS || ownWants.size() > ROWS);
        String json = JSON.toJSONString(context, JSONWriter.Feature.WriteNulls);
        return json.length() <= 8000 ? json : "";
    }

    private static Map<String, Object> row(Long id, String titleKey, String title, String state,
                                           String priceKey, Object price) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put(titleKey, clean(title, 80));
        row.put("status", clean(state, 40));
        row.put(priceKey, price);
        return row;
    }

    public static String clean(String value, int max) {
        if (value == null) return "";
        String cleaned = value.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").trim();
        if (cleaned.codePointCount(0, cleaned.length()) <= max) return cleaned;
        return cleaned.substring(0, cleaned.offsetByCodePoints(0, max));
    }
}
