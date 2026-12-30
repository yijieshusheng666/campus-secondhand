package com.example.demo.controller;

import com.alibaba.fastjson2.JSONObject;
import com.example.demo.auth.AuthContext;
import com.example.demo.entity.Goods;
import com.example.demo.mapper.GoodsMapper;
import com.example.demo.service.AiClient;
import com.example.demo.service.AiGoodsCandidates;
import com.example.demo.service.AiInputs;
import com.example.demo.service.AiIndexRebuildService;
import com.example.demo.service.KeywordUtil;
import com.example.demo.service.PersonalAiContext;
import com.example.demo.web.ApiResponses;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** AI application boundary: validate and forward only allowlisted data. MySQL, not AI, is
 * authoritative for goods availability, prices, and the authenticated user's private records. */
@RestController
@RequestMapping("/api/ai")
public class AiController {
    // The Java proxy sometimes must answer without calling Python (guest or failed private snapshot).
    // A generic login prompt must never imply that a real payout/payment capability exists.
    private static final String SIMULATED_FUNDS_NOTICE = "安全提示：本系统仅模拟交易状态，不接收、托管、冻结或转移真实资金，不发生真实付款、退款、放款或提现，不收取真实交易费用；没有提现门槛、手续费或到账时间承诺。请勿私下转账。";
    private static final int OVER_FETCH_FACTOR = 3;
    private static final int PRICE_SAMPLE_SIZE = 12;
    private static final int MIN_PRICE_SAMPLES = 2;
    private static final double PRICE_RELATIVE_FLOOR = 0.35;
    private static final int PRICE_GRAM_LIMIT = 20;

    private final AiClient aiClient;
    private final GoodsMapper goodsMapper;
    private final PersonalAiContext personalAiContext;
    private final AiIndexRebuildService indexRebuild;

    public AiController(AiClient aiClient, GoodsMapper goodsMapper, PersonalAiContext personalAiContext,
                        AiIndexRebuildService indexRebuild) {
        this.aiClient = aiClient;
        this.goodsMapper = goodsMapper;
        this.personalAiContext = personalAiContext;
        this.indexRebuild = indexRebuild;
    }

    @ExceptionHandler(AiClient.RequestFailure.class)
    public ResponseEntity<Map<String, Object>> aiFailure(AiClient.RequestFailure failure) {
        // Failures before the SSE response starts must have an explicit safe JSON representation.
        // The client sends Accept:text/event-stream, which otherwise prevents conversion of a Map.
        ResponseEntity.BodyBuilder response = ResponseEntity.status(failure.getStatus())
                .contentType(MediaType.APPLICATION_JSON);
        if (failure.getStatus() == 429) response.header("Retry-After", "60");
        return response.body(Map.of("success", false, "available", false, "message", failure.getMessage()));
    }

    @GetMapping("/health")
    public ResponseEntity<?> health() {
        JSONObject response = aiClient.health();
        boolean ready = response != null && "ok".equals(response.getString("status"))
                && Boolean.TRUE.equals(response.getBoolean("ready"));
        String embedding = mode(response, "embedding", Set.of("vector", "tfidf"));
        String llm = mode(response, "llm", Set.of("api", "extractive"));
        // LLM mode denotes configuration, not a successful live provider inference.
        JSONObject index = response == null ? null : response.getJSONObject("index");
        boolean compatible = index != null && Boolean.TRUE.equals(index.getBoolean("compatible"));
        return ResponseEntity.ok(Map.of("success", ready, "available", ready, "ready", ready,
                "embedding", Map.of("mode", embedding), "llm", Map.of("mode", llm),
                "index", Map.of("compatible", compatible)));
    }

    private static String mode(JSONObject response, String group, Set<String> allowed) {
        if (response == null) return "unavailable";
        JSONObject object = response.getJSONObject(group);
        String value = object == null ? null : object.getString("mode");
        return value != null && allowed.contains(value) ? value : "unknown";
    }

    @GetMapping("/search")
    public ResponseEntity<?> semanticSearch(
            @RequestParam String keyword,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) Double maxPrice,
            @RequestParam(defaultValue = "12") int topK,
            @RequestParam(defaultValue = "1") int page) {
        final String query;
        try { query = com.example.demo.web.CatalogSearchQuery.normalize(keyword); }
        catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(ApiResponses.fail(e.getMessage()));
        }
        String selectedCategory = normalizeCategory(category);
        int count = AiInputs.range(topK, "topK", 1, 50);
        int pageNumber = AiInputs.range(page, "page", 1, 10000);
        if (maxPrice != null && (!Double.isFinite(maxPrice) || maxPrice < 0 || maxPrice > 100000000))
            throw AiInputs.invalid("maxPrice");
        if (query.isEmpty()) return ResponseEntity.ok(searchResult(List.of(), List.of(), "unavailable", pageNumber, count, false));
        // AI is an optional, bounded candidate source; it cannot suppress authoritative
        // literal/keyword matches or determine whether goods are public.
        AiClient.SearchResult retrieval = aiClient.searchDetailed(query, Math.min(100, count * OVER_FETCH_FACTOR), null);
        List<Long> ids = retrieval.hits().stream()
                .map(hit -> ((Number)hit.get("goodsId")).longValue()).distinct().toList();
        // A single ranked SQL read performs union, deduplication, availability, filter and pagination.
        List<Goods> rows = goodsMapper.findPublicSearchPage(selectedCategory,query,maxPrice,ids,
                count + 1, (long)(pageNumber - 1) * count);
        boolean more = rows.size() > count;
        List<Goods> filtered = rows.stream().limit(count)
                .filter(AiGoodsCandidates::listed)
                .filter(g -> selectedCategory == null || selectedCategory.equals(g.getCategory()))
                .filter(g -> maxPrice == null || (g.getPrice() != null && g.getPrice().doubleValue() <= maxPrice))
                .toList();
        return ResponseEntity.ok(searchResult(filtered, ids, retrieval.mode(), pageNumber, count, more));
    }

    // Stable Java invocation for non-HTTP regression and internal callers.
    public ResponseEntity<?> semanticSearch(String keyword, String category, Double maxPrice, int topK) {
        return semanticSearch(keyword, category, maxPrice, topK, 1);
    }

    private static Map<String, Object> searchResult(List<Goods> goods, List<Long> aiIds, String mode,
                                                     int page, int size, boolean more) {
        Set<Long> candidates = Set.copyOf(aiIds);
        boolean aiContributed = ("vector".equals(mode) || "tfidf".equals(mode))
                && goods.stream().anyMatch(g -> candidates.contains(g.getId()));
        return Map.of("success", true, "semantic", aiContributed,
                "data", goods, "mode", mode, "embeddingMode", mode,
                "searchMode", aiContributed && "vector".equals(mode) ? "hybrid" : "keyword",
                "page", page, "size", size, "hasMore", more);
    }

    /** Admin-only and bounded. A too-large catalog must be handled with a migration/partition plan;
     * never silently replace the AI corpus with a partial rebuild. */
    @PostMapping("/reindex")
    public ResponseEntity<?> reindex() {
        requireAdmin();
        AiIndexRebuildService.Result result = indexRebuild.rebuild();
        return ResponseEntity.status(result.success() ? 200 : 503).body(Map.of("success", result.success(),
                "indexed", result.count(),
                "message", result.success() ? "索引重建完成" : "AI 服务未确认重建成功"));
    }

    public static String buildIndexText(Goods goods) {
        return PersonalAiContext.clean(String.join(" ",
                string(goods.getTitle()), string(goods.getCategory()),
                string(goods.getDescription()), string(goods.getCourseCode())), 2000);
    }

    private static String string(String value) { return value == null ? "" : value; }

    private record ChatInput(Map<String, Object> payload, Long userId, boolean personal, String directAnswer) { }

    private ChatInput chatInput(Map<String, Object> body) {
        String question = AiInputs.text(body, "question", AiInputs.MAX_QUESTION).trim();
        List<Map<String, String>> history = AiInputs.turns(body, "history", 12, 500, Set.of("user", "assistant"));
        // Never accept personalContext, personal_context, personalRequest, operator, userId,
        // client-selected top_k, roles, or any other authority-bearing fields from the caller.
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("question", question);
        payload.put("top_k", 4);
        Long uid = AuthContext.userIdOrNull();
        boolean personal = PersonalAiContext.isPersonal(question, history);
        // Personal deterministic responses need no historical transcript. For ordinary queries,
        // remove identifiable prior personal exchanges so private records do not reach the model.
        payload.put("history", personal ? List.of() : PersonalAiContext.publicHistory(history));
        if (question.isBlank()) return new ChatInput(payload, uid, false,
                "请告诉我你想问什么，比如「怎么退款」「有没有便宜的台灯」。");
        if (personal) {
            payload.put("personalRequest", true);
            if (uid == null) return new ChatInput(payload, uid, true, "请先登录，再到个人中心查询你的商品、订单或求购记录。");
            try {
                String context = personalAiContext.snapshot(uid);
                if (context == null || context.isBlank()) return new ChatInput(payload, uid, true,
                        "暂时无法读取个人记录，请到个人中心核对。");
                payload.put("personalContext", context);
            } catch (RuntimeException e) {
                // Do not turn a failed private-data read into a misleading knowledge-base answer.
                return new ChatInput(payload, uid, true, "暂时无法读取个人记录，请到个人中心核对。");
            }
        }
        return new ChatInput(payload, uid, personal, null);
    }

    @PostMapping("/chat")
    public ResponseEntity<?> chat(@RequestBody(required = false) Map<String, Object> body) {
        ChatInput input = chatInput(body);
        if (input.directAnswer() != null) {
            return ResponseEntity.ok(directAnswer(input.directAnswer(), input.personal()));
        }
        try {
            JSONObject response = aiClient.chat(input.payload());
            if (response == null) throw new AiClient.RequestFailure(503, "AI 服务暂不可用");
            // A personal request must be answered by the explicit personal path, never a KB result.
            if (input.personal() && !Boolean.TRUE.equals(response.getBoolean("personal"))) {
                return ResponseEntity.ok(directAnswer("暂时无法可靠处理个人记录，请到个人中心查看。", true));
            }
            String answer = response.getString("answer");
            if (answer == null || answer.isBlank()) throw new AiClient.RequestFailure(502, "AI 服务响应无效");
            Map<String, Object> result = new LinkedHashMap<>(response);
            result.put("success", true);
            result.put("available", !"unavailable".equals(response.getString("mode")));
            if (input.personal()) { result.put("sources", List.of()); result.put("personal", true); }
            return ResponseEntity.ok(result);
        } catch (AiClient.RequestFailure failure) {
            if (failure.getStatus() == 429) throw failure;
            if (input.personal()) return ResponseEntity.ok(directAnswer("个人记录暂无法读取，请到个人中心核对。", true));
            return ResponseEntity.ok(Map.of("success", false, "available", false, "mode", "unavailable",
                    "answer", "", "sources", List.of(), "message", failure.getMessage()));
        }
    }

    private static Map<String, Object> directAnswer(String answer, boolean personal) {
        String disclosed = personal && !answer.contains(SIMULATED_FUNDS_NOTICE)
                ? answer + "\n\n" + SIMULATED_FUNDS_NOTICE : answer;
        return Map.of("success", true, "available", !personal, "mode", personal ? "personal_unavailable" : "none",
                "personal", personal, "refused", personal, "answer", disclosed, "sources", List.of());
    }

    @PostMapping("/chat/stream")
    public ResponseEntity<StreamingResponseBody> chatStream(@RequestBody(required = false) Map<String, Object> body) {
        // Build the private context and trusted identity on the authenticated request thread
        // before Spring dispatches async handling and clears its ThreadLocal.
        ChatInput input = chatInput(body);
        StreamingResponseBody stream = out -> {
            if (input.directAnswer() == null) {
                aiClient.streamChat(input.payload(), input.userId(), input.personal(), out);
            } else {
                Map<String, Object> answer = directAnswer(input.directAnswer(), input.personal());
                AiClient.writeEvent(out, Map.of("event", "meta", "personal", input.personal(),
                        "refused", input.personal(), "sources", List.of()));
                AiClient.writeEvent(out, Map.of("event", "delta", "text", answer.get("answer")));
                Map<String, Object> done = new LinkedHashMap<>(answer);
                done.put("event", "done");
                AiClient.writeEvent(out, done);
            }
        };
        return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM)
                .header(HttpHeaders.CACHE_CONTROL, "no-store").header("X-Accel-Buffering", "no")
                .body(stream);
    }

    @PostMapping("/summarize")
    public ResponseEntity<?> summarize(@RequestBody(required = false) Map<String, Object> body) {
        List<Map<String, String>> messages = AiInputs.turns(body, "messages", 100, 1000,
                Set.of("mine", "peer", "user", "assistant", "buyer", "seller"));
        return ResponseEntity.ok(wrap(aiClient.summarize(messages, AiInputs.text(body, "goodsTitle", 200),
                AiInputs.price(body, "goodsPrice"))));
    }

    @PostMapping("/negotiate")
    public ResponseEntity<?> negotiate(@RequestBody(required = false) Map<String, Object> body) {
        return ResponseEntity.ok(wrap(aiClient.negotiate(AiInputs.text(body, "goodsTitle", 200),
                AiInputs.price(body, "goodsPrice"), AiInputs.text(body, "description", 2000))));
    }

    @PostMapping("/moderate")
    public ResponseEntity<?> moderate(@RequestBody(required = false) Map<String, Object> body) {
        JSONObject response = aiClient.moderate(AiInputs.text(body, "title", 100),
                AiInputs.text(body, "description", 2000));
        // Caller must not interpret absence as pass. Goods publishing runs local rules and manual review.
        return ResponseEntity.ok(response == null
                ? Map.of("success", false, "available", false, "level", "warn",
                        "message", "AI 审核不可用，商品需人工审核")
                : wrap(response));
    }

    @PostMapping("/vision")
    public ResponseEntity<?> vision(@RequestBody(required = false) Map<String, Object> body) {
        String image = AiInputs.text(body, "image", AiInputs.MAX_ENCODED_IMAGE);
        String mime = AiInputs.visionMime(image, AiInputs.text(body, "mime", 32));
        return ResponseEntity.ok(wrap(aiClient.vision(image, mime)));
    }

    @GetMapping("/price-suggest")
    public ResponseEntity<?> priceSuggest(@RequestParam String title,
                                          @RequestParam(required = false) String category,
                                          @RequestParam(required = false) String description) {
        String query = AiInputs.bounded(title, "title", 100).trim();
        AiInputs.bounded(description, "description", 2000);
        String selectedCategory = normalizeCategory(category);
        if (query.isEmpty()) return ResponseEntity.ok(Map.of("success", true, "available", false,
                "message", "先填商品标题，我再帮你估个价"));

        AiClient.SearchResult retrieval = aiClient.searchDetailed(query, PRICE_SAMPLE_SIZE * 2, 0.0);
        Map<Long, Double> candidateScores = new LinkedHashMap<>();
        double best = retrieval.hits().stream().mapToDouble(hit -> ((Number)hit.get("score")).doubleValue())
                .max().orElse(0);
        double floor = best * PRICE_RELATIVE_FLOOR;
        for (Map<String, Object> hit : retrieval.hits()) {
            double value = ((Number)hit.get("score")).doubleValue();
            if (value >= floor && value > 0) candidateScores.put(((Number)hit.get("goodsId")).longValue(), value);
        }
        Map<Long, Goods> rows = new LinkedHashMap<>(AiGoodsCandidates.candidates(goodsMapper, selectedCategory, query, 160));
        rows.putAll(AiGoodsCandidates.batch(goodsMapper, candidateScores.keySet()));
        List<String> grams = KeywordUtil.grams(query, PRICE_GRAM_LIMIT);
        for (Goods goods : rows.values()) {
            if (!eligiblePricing(goods, selectedCategory) || grams.isEmpty()) continue;
            String text = (string(goods.getTitle()) + " " + string(goods.getCategory()) + " " +
                    string(goods.getDescription()) + " " + string(goods.getCourseCode())).toLowerCase(java.util.Locale.ROOT);
            long hits = grams.stream().filter(text::contains).count();
            if (hits > 0) candidateScores.merge(goods.getId(), hits / (double)grams.size(), Math::max);
        }
        List<Long> ranked = new ArrayList<>(candidateScores.keySet());
        ranked.sort((a, b) -> Double.compare(candidateScores.get(b), candidateScores.get(a)));
        Map<Long, Goods> samples = new LinkedHashMap<>();
        for (Long id : ranked) {
            if (samples.size() >= PRICE_SAMPLE_SIZE) break;
            Goods g = rows.get(id);
            if (eligiblePricing(g, selectedCategory)) samples.put(id, g);
        }
        int exactCount = samples.size();
        boolean coarse = exactCount < MIN_PRICE_SAMPLES;
        if (coarse && selectedCategory != null) {
            // Bounded category fallback uses the already-fetched candidates (no second table scan).
            for (Goods goods : rows.values()) {
                if (samples.size() >= PRICE_SAMPLE_SIZE) break;
                if (eligiblePricing(goods, selectedCategory)) samples.putIfAbsent(goods.getId(), goods);
            }
        }
        if (samples.size() < MIN_PRICE_SAMPLES) {
            return ResponseEntity.ok(Map.of("success", true, "available", false,
                    "message", "同类商品太少，暂时估不出可靠参考价"));
        }
        List<BigDecimal> prices = samples.values().stream().map(Goods::getPrice).sorted().toList();
        int size = prices.size();
        BigDecimal median = size % 2 == 1 ? prices.get(size / 2)
                : prices.get(size / 2 - 1).add(prices.get(size / 2)).divide(BigDecimal.valueOf(2), 2, RoundingMode.HALF_UP);
        BigDecimal low = prices.get((int)Math.floor((size - 1) * 0.25));
        BigDecimal high = prices.get((int)Math.ceil((size - 1) * 0.75));
        List<Map<String, Object>> sampleViews = new ArrayList<>();
        for (Goods goods : samples.values()) {
            // Historical sold samples affect only the aggregate; never disclose their private details.
            if (!AiGoodsCandidates.listed(goods)) continue;
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", goods.getId());
            view.put("title", goods.getTitle());
            view.put("price", goods.getPrice());
            view.put("category", goods.getCategory());
            view.put("status", goods.getStatus());
            sampleViews.add(view);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("available", true);
        result.put("suggested", median);
        result.put("low", low);
        result.put("high", high);
        result.put("sampleCount", size);
        result.put("exactCount", exactCount);
        result.put("coarse", coarse);
        result.put("samples", sampleViews);
        result.put("message", "基于有限近期在售及匿名历史样本" + (coarse ? "粗估" : "参考") +
                "，非实际成交估值：¥" + median.stripTrailingZeros().toPlainString());
        return ResponseEntity.ok(result);
    }

    private static boolean eligiblePricing(Goods goods, String category) {
        return AiGoodsCandidates.pricingVisible(goods) && (category == null || category.equals(goods.getCategory()));
    }

    private static String normalizeCategory(String category) {
        String selected = AiInputs.bounded(category, "category", 100).trim();
        return selected.isEmpty() || "全部".equals(selected) || "不限".equals(selected) ? null : selected;
    }

    private static void requireAdmin() {
        if (!AuthContext.isAdmin() || AuthContext.userIdOrNull() == null)
            throw new AiClient.RequestFailure(403, "需要管理员权限");
    }

    // ---- Knowledge operations: require administrator identity at the controller too ----
    @GetMapping("/ops/kb/shards")
    public ResponseEntity<?> kbShards() {
        return ops(HttpMethod.GET, "/ai/ops/kb/shards", null);
    }

    @GetMapping("/ops/kb/entries")
    public ResponseEntity<?> kbEntries(@RequestParam(required = false) String shard,
                                      @RequestParam(name = "q", required = false) String keyword,
                                      @RequestParam(defaultValue = "2000") int limit,
                                      @RequestParam(defaultValue = "0") int offset) {
        String checkedShard = AiInputs.shard(shard);
        String checkedKeyword = AiInputs.bounded(keyword, "q", 200);
        String path = "/ai/ops/kb/entries?limit=" + AiInputs.range(limit, "limit", 1, 2000)
                + "&offset=" + AiInputs.range(offset, "offset", 0, 2000)
                + (checkedShard.isEmpty() ? "" : "&shard=" + checkedShard)
                + (checkedKeyword.isEmpty() ? "" : "&q=" + URLEncoder.encode(checkedKeyword, StandardCharsets.UTF_8));
        return ops(HttpMethod.GET, path, null);
    }

    @PostMapping("/ops/kb/entries")
    public ResponseEntity<?> kbCreate(@RequestBody Map<String, Object> body) {
        requireAdmin();
        try {
            return ops(HttpMethod.POST, "/ai/ops/kb/entries", AiInputs.knowledge(body));
        } catch (AiClient.RequestFailure failure) {
            if (failure.getStatus() == 409)
                throw new AiClient.RequestFailure(409, "知识 ID 已存在，请更换新增 ID 或使用编辑功能");
            throw failure;
        }
    }

    @PutMapping("/ops/kb/entries/{id}")
    public ResponseEntity<?> kbUpdate(@PathVariable("id") String id, @RequestBody Map<String, Object> body) {
        requireAdmin();
        Map<String, Object> checked = AiInputs.knowledgeUpdate(id, body);
        try {
            return ops(HttpMethod.PUT, "/ai/ops/kb/entries/" + id, checked);
        } catch (AiClient.RequestFailure failure) {
            if (failure.getStatus() == 404)
                throw new AiClient.RequestFailure(404, "知识条目已不存在，请刷新列表后重试");
            throw failure;
        }
    }

    @PostMapping("/ops/kb/reindex")
    public ResponseEntity<?> kbReindex() {
        return ops(HttpMethod.POST, "/ai/ops/kb/reindex", Map.of());
    }

    @DeleteMapping("/ops/kb/entries/{id}")
    public ResponseEntity<?> kbDelete(@PathVariable("id") String id) {
        return ops(HttpMethod.DELETE, "/ai/ops/kb/entries/" + AiInputs.id(id), null);
    }

    @PostMapping("/ops/kb/import")
    public ResponseEntity<?> kbImport(@RequestBody Map<String, Object> body) {
        requireAdmin();
        Object raw = body.get("entries");
        if (!(raw instanceof List<?> entries) || entries.isEmpty() || entries.size() > 100) throw AiInputs.invalid("entries");
        List<Map<String, Object>> checked = new ArrayList<>();
        for (Object item : entries) {
            if (!(item instanceof Map<?, ?> entry)) throw AiInputs.invalid("entries");
            checked.add(AiInputs.knowledge(entry));
        }
        return ops(HttpMethod.POST, "/ai/ops/kb/import", Map.of("entries", checked));
    }

    @GetMapping("/ops/kb/audit")
    public ResponseEntity<?> kbAudit(@RequestParam(defaultValue = "50") int limit) {
        return ops(HttpMethod.GET, "/ai/ops/kb/audit?limit=" + AiInputs.range(limit, "limit", 1, 500), null);
    }

    @GetMapping("/ops/kb/entries.csv")
    public ResponseEntity<?> kbExport() {
        return csv("/ai/ops/kb/entries.csv", "knowledge.csv");
    }

    @GetMapping("/ops/stats/summary")
    public ResponseEntity<?> statsSummary() { return ops(HttpMethod.GET, "/ai/ops/stats/summary", null); }

    @GetMapping("/ops/stats/top-questions")
    public ResponseEntity<?> statsTop(@RequestParam(defaultValue = "10") int limit) {
        return ops(HttpMethod.GET, "/ai/ops/stats/top-questions?limit=" + AiInputs.range(limit, "limit", 1, 500), null);
    }

    @GetMapping("/ops/stats/misses")
    public ResponseEntity<?> statsMisses(@RequestParam(defaultValue = "50") int limit) {
        return ops(HttpMethod.GET, "/ai/ops/stats/misses?limit=" + AiInputs.range(limit, "limit", 1, 500), null);
    }

    @GetMapping("/ops/stats/misses.csv")
    public ResponseEntity<?> statsMissesCsv() { return csv("/ai/ops/stats/misses.csv", "misses.csv"); }

    private ResponseEntity<?> ops(HttpMethod method, String path, Object body) {
        requireAdmin();
        return ResponseEntity.ok(aiClient.json(method, path, body));
    }

    private ResponseEntity<?> csv(String path, String filename) {
        requireAdmin();
        byte[] bytes = aiClient.bytes(path);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType("text/csv;charset=UTF-8"));
        headers.setContentDisposition(org.springframework.http.ContentDisposition.attachment().filename(filename).build());
        headers.setCacheControl("no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        return ResponseEntity.ok().headers(headers).body(new ByteArrayResource(bytes));
    }

    private static Map<String, Object> wrap(JSONObject response) {
        if (response == null) return Map.of("success", false, "available", false);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("available", true);
        result.putAll(response);
        return result;
    }
}
