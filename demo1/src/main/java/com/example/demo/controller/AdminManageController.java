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
import com.example.demo.service.GoodsIndexSync;
import com.example.demo.service.OrderLifecycle;
import com.example.demo.auth.PasswordPolicy;
import com.example.demo.mapper.AuthSessionMapper;
import com.example.demo.service.IdentityPrivacy;
import com.example.demo.service.IdentityInput;
import com.example.demo.service.OrderStateMachine;
import com.example.demo.service.TradeUserLocks;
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
    // Password resets require an explicit new strong credential; no default.

    @Autowired
    private GoodsMapper goodsMapper;

    @Autowired
    private GoodsAuditLogMapper auditLogMapper;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private GoodsIndexSync index;
    @Autowired private OrderLifecycle lifecycle;
    @Autowired private AuthSessionMapper sessions;
    @Autowired private IdentityPrivacy identityPrivacy;

    @Autowired
    private PasswordEncoder passwordEncoder;

    // ---- 商品审核 ----

    /**
     * 审核商品：通过后上架到「在售」并写入 AI 索引；驳回则记为「未通过」并记录原因。
     */
    @PutMapping("/goods/{id}/audit")
    @Transactional
    public ResponseEntity<?> auditGoods(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        if (!activeAdminLocked()) return forbidden();
        goodsMapper.lockById(id);
        Goods goods = goodsMapper.findById(id);
        if (goods == null) {
            return ResponseEntity.status(404).body(ApiResponses.fail("商品不存在"));
        }
        if (AuthContext.requireUserId().equals(goods.getUserId())) return ResponseEntity.status(403).body(ApiResponses.fail("不能审核自己发布的商品"));
        if (!Goods.STATUS_PENDING.equals(goods.getStatus())) {
            return ResponseEntity.badRequest().body(ApiResponses.fail(
                    "只能审核「" + Goods.STATUS_PENDING + "」状态的商品，当前状态是「" + goods.getStatus() + "」"));
        }

        if (!(body.get("approved") instanceof Boolean)) return ResponseEntity.badRequest().body(ApiResponses.fail("请选择审核结论"));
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

        index.enqueue(id);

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
        if (!activeAdminLocked()) return forbidden();
        String role = RequestUtils.textOf(body, "role");
        if (!"user".equals(role) && !"admin".equals(role)) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("角色只能是 user 或 admin"));
        }
        if (id.equals(AuthContext.requireUserId())) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("不能修改自己的角色"));
        }
        User user = userMapper.findByIdForUpdate(id);
        if (user == null) {
            return ResponseEntity.status(404).body(ApiResponses.fail("用户不存在"));
        }
        userMapper.updateRole(id,role);
        sessions.deleteByUserId(id);
        return ResponseEntity.ok(ApiResponses.ok(
                "admin".equals(role) ? "已设为管理员" : "已设为普通用户"));
    }

    /** Seller eligibility changes in the same transaction as account and session state.
     * Keep stock, audit decisions and historic orders intact; reconcile the AI index asynchronously. */
    @PutMapping("/users/{id}/status")
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public ResponseEntity<?> changeEnabled(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        if (!AuthContext.isAdmin()) return forbidden();
        Long actor=AuthContext.requireUserId();
        if (id.equals(actor)) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("不能禁用当前登录的管理员账号"));
        }
        if (!(body.get("enabled") instanceof Boolean)) return ResponseEntity.badRequest().body(ApiResponses.fail("请选择账号状态"));
        // Lock actor and target in the same order as purchase/payment. An active
        // actor cannot disable themselves; concurrent mutual disables cannot leave zero active admins.
        Map<Long,User> locked=TradeUserLocks.lock(userMapper,actor,id);
        User administrator=locked.get(actor);
        if(!TradeUserLocks.enabled(administrator)||!"admin".equals(administrator.getRole())) return forbidden();
        User user=locked.get(id);
        if (user == null) {
            return ResponseEntity.status(404).body(ApiResponses.fail("用户不存在"));
        }
        boolean enabled=boolOf(body.get("enabled"));
        boolean changed=enabled!=TradeUserLocks.enabled(user);
        userMapper.updateEnabled(id,enabled);
        sessions.deleteByUserId(id);
        if(changed) index.enqueueSeller(id);
        return ResponseEntity.ok(ApiResponses.ok(enabled ? "账号已启用，合法在售商品恢复交易资格" :
                "账号已禁用，暂停该卖家新交易；已有订单记录和售后权益保留"));
    }

    /** Temporary strong password; must be changed after first login. */
    @PostMapping("/users/{id}/reset-password")
    @Transactional
    public ResponseEntity<?> resetPassword(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        if (!activeAdminLocked()) return forbidden();
        User user = userMapper.findByIdForUpdate(id);
        if (user == null) {
            return ResponseEntity.status(404).body(ApiResponses.fail("用户不存在"));
        }
        String password=body.get("password") instanceof String p?p:"";
        if (!PasswordPolicy.isStrong(password)) return ResponseEntity.badRequest().body(ApiResponses.fail("请使用强临时密码"));
        userMapper.updatePassword(id,passwordEncoder.encode(password),true);
        sessions.deleteByUserId(id);
        return ResponseEntity.ok(ApiResponses.ok("密码已重置，旧登录令牌已失效，首次登录须修改密码"));
    }

    /** Only approve after independently verifying official school records; record the actor. */
    @PutMapping("/users/{id}/verification")
    @Transactional
    public ResponseEntity<?> verifyIdentity(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        if (!activeAdminLocked()) return forbidden();
        if (id.equals(AuthContext.requireUserId())) return ResponseEntity.badRequest().body(ApiResponses.fail("不能审批自己的实名申请"));
        String evidence = IdentityInput.evidenceReference(body == null ? null : body.get("evidenceReference"));
        if (evidence == null) return ResponseEntity.badRequest().body(ApiResponses.fail(IdentityInput.REFERENCE_ERROR));
        if (!(body.get("approved") instanceof Boolean)) return ResponseEntity.badRequest().body(ApiResponses.fail("请选择审核结论"));
        User user = userMapper.findByIdForUpdate(id);
        if (user == null || user.getRealName() == null || !"PENDING".equals(user.getVerificationStatus()))
            return ResponseEntity.badRequest().body(ApiResponses.fail("需先核对学校权威记录并填写证据编号"));
        if(!identityPrivacy.reviewedClaimRecently(user,AuthContext.requireUserId()))
            return ResponseEntity.status(409).body(ApiResponses.fail("请先打开本次待审身份详情并核对校方记录（30分钟内有效）"));
        boolean approved = boolOf(body.get("approved"));
        LocalDateTime now=LocalDateTime.now();
        if(!identityPrivacy.recordDecision(user,approved,AuthContext.requireUserId(),evidence,now))
            return ResponseEntity.status(409).body(ApiResponses.fail("实名申请状态已变化"));
        return ResponseEntity.ok(ApiResponses.ok(approved ? "人工认证通过" : "未通过认证"));
    }

    // ---- 订单管理 ----

    /** 管理员关闭「待付款」订单：订单取消、商品重新上架。 */
    @PutMapping("/orders/{id}/close")
    @Transactional
    public ResponseEntity<?> closeOrder(@PathVariable Long id) {
        if (!activeAdminLocked()) return forbidden();
        Order order = orderMapper.findByIdForUpdate(id);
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

        lifecycle.transitionLocked(order,OrderStateMachine.CANCELLED,AuthContext.requireUserId(),"管理员关闭待付款订单");
        return ResponseEntity.ok(ApiResponses.ok("订单已关闭，商品已重新上架"));
    }

    /** Lock the enabled admin set in deterministic order; an already-demoted actor cannot race another admin. */
    private boolean activeAdminLocked() {
        return AuthContext.isAdmin() && userMapper.lockActiveAdminIds().contains(AuthContext.requireUserId());
    }
    private ResponseEntity<?> forbidden() {
        return ResponseEntity.status(403).body(ApiResponses.fail("需要有效管理员权限"));
    }
    private boolean boolOf(Object raw) {
        if (raw instanceof Boolean b) {
            return b;
        }
        return raw != null && "true".equalsIgnoreCase(raw.toString());
    }
}
