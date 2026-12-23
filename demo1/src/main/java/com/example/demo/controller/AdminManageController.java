package com.example.demo.controller;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.demo.auth.AuthContext;
import com.example.demo.entity.Goods;
import com.example.demo.entity.GoodsAuditLog;
import com.example.demo.entity.Order;
import com.example.demo.entity.User;
import com.example.demo.mapper.GoodsAuditLogMapper;
import com.example.demo.mapper.GoodsMapper;
import com.example.demo.mapper.OrderMapper;
import com.example.demo.mapper.UserMapper;
import com.example.demo.service.AiClient;
import com.example.demo.service.OrderStateMachine;
import com.example.demo.web.ApiResponses;
import com.example.demo.web.RequestUtils;

/**
 * 管理端写操作：商品审核、用户管理、订单关闭。
 * 整个类挂在 {@code /api/admin/**} 下，由 AuthInterceptor 统一校验 {@code role=admin}。
 */
@RestController
@RequestMapping("/api/admin")
public class AdminManageController {

    /** 管理员重置密码后的默认口令 */
    private static final String DEFAULT_PASSWORD = "123456";

    @Autowired
    private GoodsMapper goodsMapper;

    @Autowired
    private GoodsAuditLogMapper auditLogMapper;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private AiClient aiClient;

    @Autowired
    private PasswordEncoder passwordEncoder;

    // ---- 商品审核 ----

    /**
     * 审核商品：通过后上架到「在售」并写入 AI 索引；驳回则记为「未通过」并记录原因。
     */
    @PutMapping("/goods/{id}/audit")
    @Transactional
    public ResponseEntity<?> auditGoods(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Goods goods = goodsMapper.findById(id);
        if (goods == null) {
            return ResponseEntity.status(404).body(ApiResponses.fail("商品不存在"));
        }
        if (!Goods.STATUS_PENDING.equals(goods.getStatus())) {
            return ResponseEntity.badRequest().body(ApiResponses.fail(
                    "只能审核「" + Goods.STATUS_PENDING + "」状态的商品，当前状态是「" + goods.getStatus() + "」"));
        }

        boolean approved = boolOf(body.get("approved"));
        String reason = RequestUtils.textOf(body, "reason");
        if (!approved && reason.isEmpty()) {
            reason = "内容不符合平台规范";
        }
        if (reason.length() > 200) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("驳回原因不能超过 200 字"));
        }

        goods.setStatus(approved ? Goods.STATUS_ON_SALE : Goods.STATUS_REJECTED);
        goods.setRejectReason(approved ? null : reason);
        goodsMapper.update(goods);

        GoodsAuditLog log = new GoodsAuditLog();
        log.setGoodsId(goods.getId());
        log.setAdminId(AuthContext.requireUserId());
        log.setAction(approved ? GoodsAuditLog.ACTION_APPROVE : GoodsAuditLog.ACTION_REJECT);
        log.setReason(approved ? null : reason);
        log.setCreatedAt(LocalDateTime.now());
        auditLogMapper.insert(log);

        if (approved) {
            // 审核通过才进向量索引，待审核 / 未通过商品不会被语义检索命中
            aiClient.indexGoods(goods.getId(), AiController.buildIndexText(goods));
        }

        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("status", goods.getStatus());
        return ResponseEntity.ok(ApiResponses.ok(
                approved ? "审核通过，商品已上架" : "已驳回该商品", extras));
    }

    // ---- 用户管理 ----

    /** 修改用户角色：只能是 user / admin，且不允许修改自己的角色。 */
    @PutMapping("/users/{id}/role")
    @Transactional
    public ResponseEntity<?> changeRole(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        String role = RequestUtils.textOf(body, "role");
        if (!"user".equals(role) && !"admin".equals(role)) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("角色只能是 user 或 admin"));
        }
        if (id.equals(AuthContext.requireUserId())) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("不能修改自己的角色"));
        }
        User user = userMapper.findById(id);
        if (user == null) {
            return ResponseEntity.status(404).body(ApiResponses.fail("用户不存在"));
        }
        user.setRole(role);
        userMapper.update(user);
        return ResponseEntity.ok(ApiResponses.ok(
                "admin".equals(role) ? "已设为管理员" : "已设为普通用户"));
    }

    /** 启用 / 禁用账号：禁用后无法登录，已签发的 token 也会在拦截器里失效。 */
    @PutMapping("/users/{id}/status")
    @Transactional
    public ResponseEntity<?> changeEnabled(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        if (id.equals(AuthContext.requireUserId())) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("不能禁用当前登录的管理员账号"));
        }
        User user = userMapper.findById(id);
        if (user == null) {
            return ResponseEntity.status(404).body(ApiResponses.fail("用户不存在"));
        }
        boolean enabled = boolOf(body.get("enabled"));
        user.setEnabled(enabled);
        userMapper.update(user);
        return ResponseEntity.ok(ApiResponses.ok(enabled ? "账号已启用" : "账号已禁用"));
    }

    /** 重置密码为默认口令 123456。 */
    @PostMapping("/users/{id}/reset-password")
    @Transactional
    public ResponseEntity<?> resetPassword(@PathVariable Long id) {
        User user = userMapper.findById(id);
        if (user == null) {
            return ResponseEntity.status(404).body(ApiResponses.fail("用户不存在"));
        }
        user.setPassword(passwordEncoder.encode(DEFAULT_PASSWORD));
        userMapper.update(user);
        return ResponseEntity.ok(ApiResponses.ok("密码已重置为 " + DEFAULT_PASSWORD));
    }

    // ---- 订单管理 ----

    /** 管理员关闭「待付款」订单：订单取消、商品重新上架。 */
    @PutMapping("/orders/{id}/close")
    @Transactional
    public ResponseEntity<?> closeOrder(@PathVariable Long id) {
        Order order = orderMapper.findById(id);
        if (order == null) {
            return ResponseEntity.status(404).body(ApiResponses.fail("订单不存在"));
        }
        if (!OrderStateMachine.PENDING_PAY.equals(order.getStatus())) {
            return ResponseEntity.badRequest().body(ApiResponses.fail(
                    "只能关闭「" + OrderStateMachine.PENDING_PAY + "」的订单，当前状态是「" + order.getStatus() + "」"));
        }
        if (!OrderStateMachine.canTransfer(order.getStatus(), OrderStateMachine.CANCELLED)) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("当前状态不允许关闭订单"));
        }

        order.setStatus(OrderStateMachine.CANCELLED);
        order.setEscrowStatus(OrderStateMachine.escrowOf(OrderStateMachine.CANCELLED));
        orderMapper.update(order);

        Goods goods = order.getGoodsId() == null ? null : goodsMapper.findById(order.getGoodsId());
        if (goods != null && Goods.STATUS_SOLD.equals(goods.getStatus())) {
            goods.setStatus(Goods.STATUS_ON_SALE);
            goodsMapper.update(goods);
        }
        return ResponseEntity.ok(ApiResponses.ok("订单已关闭，商品已重新上架"));
    }

    private boolean boolOf(Object raw) {
        if (raw instanceof Boolean b) {
            return b;
        }
        return raw != null && "true".equalsIgnoreCase(raw.toString());
    }
}
