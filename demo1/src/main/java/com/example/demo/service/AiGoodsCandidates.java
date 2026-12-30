package com.example.demo.service;

import com.example.demo.entity.Goods;
import com.example.demo.mapper.GoodsMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Bounded SQL candidates + one batch lookup. Never load all goods or disclose private states. */
public final class AiGoodsCandidates {
    private static final int CAP = 200;

    private AiGoodsCandidates() { }

    public static boolean listed(Goods g) {
        return g != null && g.isPubliclyPurchasable();
    }
    public static boolean pricingVisible(Goods g) {
        return g != null && Boolean.TRUE.equals(g.getSellerEnabled()) && (listed(g) || Goods.STATUS_SOLD.equals(g.getStatus())) &&
                g.getPrice() != null && g.getPrice().signum() >= 0;
    }

    public static Map<Long, Goods> batch(GoodsMapper mapper, Iterable<Long> ids) {
        List<Long> wanted = new ArrayList<>();
        for (Long id : ids) if (id != null && id > 0 && wanted.size() < CAP) wanted.add(id);
        if (wanted.isEmpty()) return Map.of();
        Map<Long, Goods> result = new LinkedHashMap<>();
        for (Goods item : mapper.findByIds(wanted)) result.put(item.getId(), item);
        return result;
    }

    /** Only a few keyword-prefix queries and a capped candidate set.
     * The bounded category sample supplies recent products when exact prefix recall is poor. */
    public static Map<Long, Goods> candidates(GoodsMapper mapper, String category, String query, int cap) {
        int max = Math.min(CAP, Math.max(1, cap));
        Map<Long, Goods> found = new LinkedHashMap<>();
        LinkedHashSet<String> terms = new LinkedHashSet<>();
        if (query != null && !query.isBlank()) {
            terms.add(query.length() <= 80 ? query : query.substring(0, 80));
            terms.addAll(KeywordUtil.grams(query, 12));
        }
        int probes = 0;
        for (String term : terms) {
            if (found.size() >= max || probes++ >= 4) break;
            int ask = Math.min(50, max - found.size());
            for (Goods item : mapper.findPricingCandidates(category, term, ask)) {
                if (pricingVisible(item)) found.putIfAbsent(item.getId(), item);
            }
        }
        if (found.size() < max) {
            for (Goods item : mapper.findPricingCandidates(category, null, max - found.size()))
                if (pricingVisible(item)) found.putIfAbsent(item.getId(), item);
        }
        return found;
    }
}
