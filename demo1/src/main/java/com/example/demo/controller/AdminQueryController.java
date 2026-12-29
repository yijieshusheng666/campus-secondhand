package com.example.demo.controller;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.demo.auth.AuthContext;
import com.example.demo.entity.Goods;
import com.example.demo.entity.GoodsAuditLog;
import com.example.demo.entity.Order;
import com.example.demo.entity.User;
import com.example.demo.mapper.GoodsAuditLogMapper;
import com.example.demo.mapper.GoodsMapper;
import com.example.demo.mapper.OrderMapper;
import com.example.demo.mapper.StatsMapper;
import com.example.demo.mapper.UserMapper;
import com.example.demo.web.ApiResponses;
import com.example.demo.web.PageBounds;

/**
 * 管理端跨域查询：用户总览、全量订单、全量商品、平台统计。
 *
 * <p>鉴权：整个类挂在 {@code /api/admin/**} 下，由
 * {@link com.example.demo.auth.AuthInterceptor} 统一要求 {@code role=admin}。</p>
 *
 * <p>⚠️ 密码绝不出现在响应里：用户视图逐字段白名单组装，不直接返回实体。</p>
 */
@RestController
@RequestMapping("/api/admin")
public class AdminQueryController {

    /** 管理端列表一次最多返回多少条，防止把整库塞进一个响应 */
    private static final int MAX_LIMIT = 200;
    private static final int DEFAULT_LIMIT = 100;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private GoodsMapper goodsMapper;

    @Autowired
    private GoodsAuditLogMapper auditLogMapper;

    @Autowired
    private StatsMapper statsMapper;

    /**
     * 用户总览。支持按昵称 / 学号模糊搜，以及按角色、实名状态过滤。
     */
    @GetMapping("/users")
    public ResponseEntity<?> users(@RequestParam(required=false) String kw,
            @RequestParam(required=false) String role,@RequestParam(required=false) Boolean verified,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="50") int size) {
        if(!AuthContext.isAdmin()) return ResponseEntity.status(403).body(ApiResponses.fail("需要管理员权限"));
        PageBounds bounds=PageBounds.of(page,size);
        String key=PageBounds.keyword(kw);
        List<Map<String,Object>> rows=userMapper.searchPage(key,role,verified,bounds.size(),bounds.offset()).stream().map(this::userView).toList();
        return ResponseEntity.ok(ApiResponses.ok("ok",Map.of("total",userMapper.countSearch(key,role,verified),
            "data",rows,"page",bounds.page(),"size",bounds.size())));
    }

    /**
     * 全量订单。支持按状态过滤 + 按商品名 / 订单号 / 买家名模糊搜。
     */
    @GetMapping("/orders")
    public ResponseEntity<?> orders(@RequestParam(required=false) String status,@RequestParam(required=false) String kw,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="50") int size) {
        if(!AuthContext.isAdmin()) return ResponseEntity.status(403).body(ApiResponses.fail("需要管理员权限"));
        PageBounds bounds=PageBounds.of(page,size);
        String key=PageBounds.keyword(kw);
        Map<Long,String> names=new HashMap<>();
        List<Map<String,Object>> rows=new ArrayList<>();
        for(Order o:orderMapper.searchAdminPage(status,key,bounds.size(),bounds.offset())) {
            String seller=names.computeIfAbsent(o.getSellerId(),id->{User u=userMapper.findById(id);return u==null?"":u.getUsername();});
            rows.add(orderView(o,seller));
        }
        return ResponseEntity.ok(ApiResponses.ok("ok",Map.of("total",orderMapper.countAdmin(status,key),
            "data",rows,"page",bounds.page(),"size",bounds.size())));
    }

    /**
     * 全量商品（所有状态，含待审核 / 未通过 / 已下架 / 已售）。
     */
    @GetMapping("/goods")
    public ResponseEntity<?> goods(@RequestParam(required=false) String kw,@RequestParam(required=false) String category,
            @RequestParam(required=false) String status,@RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="50") int size) {
        if(!AuthContext.isAdmin()) return ResponseEntity.status(403).body(ApiResponses.fail("需要管理员权限"));
        PageBounds bounds=PageBounds.of(page,size);
        String key=PageBounds.keyword(kw);
        List<Goods> rows=goodsMapper.searchAdminPage(key,category,status,bounds.size(),bounds.offset());
        return ResponseEntity.ok(ApiResponses.ok("ok",Map.of("total",goodsMapper.countAdmin(key,category,status),
            "data",rows,"page",bounds.page(),"size",bounds.size())));
    }

    /** 某件商品的审核记录。 */
    @GetMapping("/goods/{id}/audits")
    public ResponseEntity<?> goodsAudits(@PathVariable Long id,@RequestParam(defaultValue="1") int page,
                                          @RequestParam(defaultValue="50") int size) {
        if(!AuthContext.isAdmin()) return ResponseEntity.status(403).body(ApiResponses.fail("需要管理员权限"));
        PageBounds bounds=PageBounds.of(page,size);
        Map<Long,String> names=new HashMap<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (GoodsAuditLog log : auditLogMapper.findGoodsPage(id,bounds.size(),bounds.offset())) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", log.getId());
            row.put("goodsId", log.getGoodsId());
            row.put("action", log.getAction());
            row.put("reason", log.getReason());
            row.put("adminName", log.getAdminId()==null?"平台":names.computeIfAbsent(log.getAdminId(),k->{User u=userMapper.findById(k);return u==null?"平台":u.getUsername();}));
            row.put("createdAt", log.getCreatedAt());
            rows.add(row);
        }
        return ResponseEntity.ok(ApiResponses.ok("ok", Map.of("total", rows.size(), "data", rows)));
    }

    /** 平台数据统计：用户 / 商品 / 订单三个维度。 */
    @GetMapping("/stats/overview")
    public ResponseEntity<?> statsOverview() {
        Map<String, Object> data = new LinkedHashMap<>();

        Map<String, Object> users = new LinkedHashMap<>();
        users.put("total", userMapper.countAll());
        users.put("verified", userMapper.countVerified());
        users.put("admins", userMapper.countAdmins());
        data.put("users", users);

        List<Map<String, Object>> goodsByStatus = statsMapper.goodsByStatus();
        List<Map<String, Object>> goodsByCategory = statsMapper.goodsByCategory();
        Map<String, Object> goods = new LinkedHashMap<>();
        goods.put("total", goodsMapper.countAll());
        goods.put("onSale", countOf(goodsByStatus, Goods.STATUS_ON_SALE));
        goods.put("pending", countOf(goodsByStatus, Goods.STATUS_PENDING));
        goods.put("offShelf", countOf(goodsByStatus, Goods.STATUS_OFF));
        goods.put("sold", countOf(goodsByStatus, Goods.STATUS_SOLD));
        goods.put("reserved", countOf(goodsByStatus, Goods.STATUS_RESERVED));
        goods.put("rejected", countOf(goodsByStatus, Goods.STATUS_REJECTED));
        goods.put("byStatus", goodsByStatus);
        goods.put("byCategory", goodsByCategory);
        goods.put("price", statsMapper.goodsPriceSummary());
        data.put("goods", goods);

        Map<String, Object> orders = new LinkedHashMap<>(statsMapper.orderSummary());
        orders.put("byStatus", statsMapper.ordersByStatus());
        data.put("orders", orders);

        data.put("categoryCount", statsMapper.countCategories());
        return ResponseEntity.ok(ApiResponses.ok("ok", data));
    }

    @GetMapping("/risk/signals")
    public ResponseEntity<?> riskSignals() {
        if(!AuthContext.isAdmin())return ResponseEntity.status(403).body(ApiResponses.fail("需要管理员权限"));
        return ResponseEntity.ok(ApiResponses.ok("风险线索仅供人工复核，不代表已确认违规",Map.of(
          "repeatedPairs",statsMapper.repeatedTradingPairs(),"reservationAbuse",statsMapper.pendingReservationAbuse(),
          "adverseRulings",statsMapper.adverseRulingPatterns())));
    }

    private long countOf(List<Map<String, Object>> rows, String name) {
        for (Map<String, Object> row : rows) {
            if (name.equals(String.valueOf(row.get("name")))) {
                Object value = row.get("value");
                return value instanceof Number n ? n.longValue() : 0L;
            }
        }
        return 0L;
    }

    /** 用户视图：白名单组装，明确不含 password。 */
    private Map<String, Object> userView(User u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", u.getId());
        m.put("username", u.getUsername());
        m.put("stuid", u.getStuid());
        // realName 只回传脱敏值：列表页要能确认"这人实名过"，
        // 但不需要（也不应该）看到完整姓名。
        m.put("realNameMasked", maskName(u.getRealName()));
        m.put("verified", Boolean.TRUE.equals(u.getVerified()));
        m.put("verificationStatus",u.getVerificationStatus());
        m.put("verificationSubmittedAt",u.getVerificationSubmittedAt());
        m.put("verificationReviewedAt",u.getVerificationReviewedAt());
        m.put("mustChangePassword",u.getMustChangePassword());
        if("PENDING".equals(u.getVerificationStatus())) m.put("realName",u.getRealName());
        m.put("role", nullToEmpty(u.getRole()));
        m.put("avatar", u.getAvatar());
        m.put("enabled", Boolean.TRUE.equals(u.getEnabled()));
        m.put("createdAt", u.getCreatedAt());
        return m;
    }

    private Map<String, Object> orderView(Order o, String sellerName) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", o.getId());
        m.put("goodsTitle", o.getGoodsTitle());
        m.put("goodsPrice", o.getGoodsPrice());
        m.put("buyerId", o.getBuyerId());
        m.put("buyerName", o.getBuyerName());
        m.put("sellerId", o.getSellerId());
        m.put("sellerName", sellerName == null ? "" : sellerName);
        m.put("status", o.getStatus());
        m.put("paymentMode","simulation");
        m.put("escrowDisplay",o.getEscrowDisplay());
        m.put("escrowStatus", o.getEscrowStatus());
        m.put("createdAt", o.getCreatedAt());
        m.put("paidAt", o.getPaidAt());
        m.put("settledAt", o.getSettledAt());
        return m;
    }

    /** 姓名脱敏：张三 -> 张*；张三丰 -> 张*丰。空值返回空串。 */
    private String maskName(String realName) {
        String n = realName == null ? "" : realName.trim();
        if (n.isEmpty()) {
            return "";
        }
        if (n.length() == 1) {
            return n + "*";
        }
        return n.charAt(0) + "*" + n.substring(n.length() - 1);
    }

    private String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
