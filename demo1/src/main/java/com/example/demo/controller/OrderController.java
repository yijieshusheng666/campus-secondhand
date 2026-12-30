package com.example.demo.controller;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.demo.auth.AuthContext;
import com.example.demo.entity.Goods;
import com.example.demo.entity.Order;
import com.example.demo.entity.User;
import com.example.demo.mapper.GoodsMapper;
import com.example.demo.mapper.OrderMapper;
import com.example.demo.mapper.UserMapper;
import com.example.demo.service.OrderStateMachine;
import com.example.demo.service.OrderLifecycle;
import com.example.demo.service.OrderPrivacy;
import com.example.demo.service.TradeUserLocks;
import com.example.demo.mapper.OrderEventMapper;
import com.example.demo.web.PageBounds;
import com.example.demo.web.ApiResponses;
import com.example.demo.web.RequestUtils;

@RestController
@RequestMapping("/api/orders")
public class OrderController {

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private GoodsMapper goodsMapper;

    @Autowired
    private UserMapper userMapper;

    @Autowired private OrderLifecycle lifecycle;
    @Autowired private OrderPrivacy privacy;
    @Autowired private OrderEventMapper events;

    // 创建订单：保存订单快照并预订商品。买家取自 token，不再读 body 里的 buyerId
    @PostMapping
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public ResponseEntity<?> create(@RequestBody Map<String, Object> body) {
        Long goodsId = RequestUtils.longOf(body, "goodsId");
        Long buyerId = AuthContext.requireUserId();
        if (goodsId == null) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("缺少商品或买家标识"));
        }
        String receiver = RequestUtils.textOf(body, "receiver");
        String phone = RequestUtils.textOf(body, "phone");
        String address = RequestUtils.textOf(body, "address");
        if (receiver.isEmpty() || receiver.length() > 100 || !phone.matches("^[+0-9() -]{6,30}$") || address.isEmpty() || address.length() > 255) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("请填写收货人、联系电话和地址"));
        }

        if(!privacy.configured()) return ResponseEntity.status(503).body(ApiResponses.fail("订单隐私保护暂未配置"));
        // Owner is immutable: lookup cheaply, lock buyer/seller ascending before goods.
        // READ_COMMITTED is important: the pending count and goods reread after locking
        // see committed updates, not a stale snapshot established by the owner lookup.
        Long sellerId=goodsMapper.findSellerId(goodsId);
        if(sellerId==null) return ResponseEntity.badRequest().body(ApiResponses.fail("商品不存在"));
        if(buyerId.equals(sellerId)) return ResponseEntity.badRequest().body(ApiResponses.fail("不能给自己的商品下单"));
        Map<Long,User> parties=TradeUserLocks.lock(userMapper,buyerId,sellerId);
        User buyer=parties.get(buyerId);
        if(!TradeUserLocks.enabled(buyer)) return ResponseEntity.status(403).body(ApiResponses.fail("账号不可用"));
        if(!TradeUserLocks.enabled(parties.get(sellerId))) return sellerUnavailable();
        // Buyer row serializes reservation count across different goods; RC gives a current count.
        if (orderMapper.countRecentPendingByBuyer(buyerId) >= 5)
            return ResponseEntity.status(429).body(ApiResponses.fail("待付款订单过多，请先处理已有订单"));
        goodsMapper.lockById(goodsId);
        Goods goods = goodsMapper.findById(goodsId);
        if (goods == null || !sellerId.equals(goods.getUserId())) {
            return ResponseEntity.status(409).body(ApiResponses.fail("商品状态已变化，请刷新后重试"));
        }
        // 买家不能给自己的商品下单。买家身份现在来自 token，这条校验才真正拦得住人
        if (buyerId.equals(goods.getUserId())) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("不能给自己的商品下单"));
        }
        if (Goods.STATUS_SOLD.equals(goods.getStatus())) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("商品已售出"));
        }
        // 只有审核通过且在售的商品才能下单（待审核 / 已下架 / 未通过 都不行）
        if (!Goods.STATUS_ON_SALE.equals(goods.getStatus())) {
            return ResponseEntity.badRequest().body(ApiResponses.fail(
                    "商品当前状态为「" + goods.getStatus() + "」，暂不可购买"));
        }

        Order order = new Order();
        order.setGoodsId(goods.getId());
        order.setGoodsTitle(goods.getTitle());
        order.setGoodsPrice(goods.getPrice());
        order.setGoodsImage(goods.getImages().isEmpty() ? "" : goods.getImages().get(0).getImageUrl());
        order.setBuyerId(buyerId);
        order.setBuyerName(buyer != null ? buyer.getUsername() : "未知用户");
        order.setSellerId(goods.getUserId());
        order.setReceiver(receiver);
        order.setPhone(phone);
        order.setAddress(address);
        order.setStatus(OrderStateMachine.PENDING_PAY);
        order.setEscrowStatus(OrderStateMachine.ESCROW_UNPAID);
        order.setCreatedAt(LocalDateTime.now());
        privacy.protectNew(order);
        if (goodsMapper.changeStatus(goodsId, Goods.STATUS_ON_SALE, Goods.STATUS_RESERVED) != 1) {
            return ResponseEntity.status(409).body(ApiResponses.fail("商品已被其他买家预订"));
        }
        if (orderMapper.insert(order)!=1) throw new IllegalStateException("Order insert failed");
        lifecycle.created(order);

        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("orderId", order.getId());
        extras.put("status", order.getStatus());
        extras.put("escrowStatus", order.getEscrowStatus());
        extras.put("paymentMode", "simulation");
        extras.put("escrowDisplay",order.getEscrowDisplay());
        extras.put("expiresAt", order.getExpiresAt());
        extras.put("paymentRemainingSeconds", order.getPaymentRemainingSeconds());
        return ResponseEntity.ok(ApiResponses.ok(
                "下单成功，请在30分钟内完成模拟付款（不产生真实资金交易）", extras));
    }

    // 查询订单：role=buyer 我买到的，role=seller 我卖出的（"我"固定为当前登录用户）
    @GetMapping
    public List<Order> list(@RequestParam(defaultValue = "buyer") String role,
                            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="50") int size) {
        Long userId=AuthContext.requireUserId();
        PageBounds bounds=PageBounds.of(page,size);
        List<Order> rows="seller".equals(role)?orderMapper.findSellerPage(userId,bounds.size(),bounds.offset())
            :orderMapper.findBuyerPage(userId,bounds.size(),bounds.offset());
        rows.forEach(o->privacy.renderFor(o,userId));
        return rows;
    }

    @GetMapping("/{id}/events")
    public ResponseEntity<?> events(@PathVariable Long id) {
        Order order=orderMapper.findById(id);
        Long actor=AuthContext.requireUserId();
        if (order==null || (!AuthContext.isAdmin()&&!actor.equals(order.getBuyerId())&&!actor.equals(order.getSellerId())))
            return ResponseEntity.notFound().build();
        return ResponseEntity.ok(ApiResponses.ok("模拟交易记录",Map.of("paymentMode","simulation","data",events.list(id))));
    }

    /**
     * 更新订单状态。所有流转都必须通过担保交易状态机校验：
     * 1) 状态必须存在；2) 流转必须合法；3) 操作人必须是该环节的合法一方。
     * 退款或取消后商品自动重新上架。
     */
    @PutMapping("/{id}/status")
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public ResponseEntity<?> updateStatus(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Long actorId=AuthContext.requireUserId();
        Order observed=orderMapper.findById(id);
        if(observed==null||(!actorId.equals(observed.getBuyerId())&&!actorId.equals(observed.getSellerId())&&!AuthContext.isAdmin()))
            return ResponseEntity.notFound().build();
        String target = RequestUtils.textOf(body, "status");
        if (target.isEmpty()) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("订单状态不能为空"));
        }
        if (!OrderStateMachine.isKnown(target)) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("未知的订单状态：" + target));
        }

        // Only initial payment creates a simulated paid obligation. Refund rejection/
        // arbitration restores an existing obligation and must not be mistaken for new payment.
        Map<Long,User> paymentParties=Map.of();
        if(OrderStateMachine.PENDING_PAY.equals(observed.getStatus()) &&
                OrderStateMachine.PAID.equals(target) && actorId.equals(observed.getBuyerId())) {
            paymentParties=TradeUserLocks.lock(userMapper,observed.getBuyerId(),observed.getSellerId());
        }
        Order order=orderMapper.findByIdForUpdate(id);
        if(order==null||(!actorId.equals(order.getBuyerId())&&!actorId.equals(order.getSellerId())&&!AuthContext.isAdmin()))
            return ResponseEntity.notFound().build();

        String current = order.getStatus();
        if (!OrderStateMachine.canTransfer(current, target)) {
            return ResponseEntity.badRequest().body(ApiResponses.fail(
                    "不能从「" + current + "」直接变成「" + target + "」。"
                            + OrderStateMachine.describeNext(current)));
        }

        // 操作人取自 token：以前读 body 里的 userId，任意人传买卖双方的 id 就能推进别人的订单
        // 状态机声明该流转由谁发起，就必须由谁发起 —— 认不出来一律拒绝，不做「不认识就放行」。
        // 这里曾经只处理 buyer/seller 两种情况，而「仲裁中 → 已退款 / 已完成」的操作方是
        // admin，两个 if 都不进，结果任何登录用户都能直接裁定一笔纠纷、决定货款退给谁。
        String required = OrderStateMachine.actorOf(current, target);
        if (required.isEmpty()) {
            return ResponseEntity.badRequest().body(ApiResponses.fail(
                    "该流转未定义操作方，已拒绝：" + current + "→" + target));
        }
        if (OrderStateMachine.ACTOR_BUYER.equals(required) && !actorId.equals(order.getBuyerId())) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("该操作只能由买家发起"));
        }
        if (OrderStateMachine.ACTOR_SELLER.equals(required) && !actorId.equals(order.getSellerId())) {
            return ResponseEntity.badRequest().body(ApiResponses.fail("该操作只能由卖家发起"));
        }
        if (!OrderStateMachine.ACTOR_BUYER.equals(required)
                && !OrderStateMachine.ACTOR_SELLER.equals(required)
                && !OrderStateMachine.ACTOR_ADMIN.equals(required)) {
            return ResponseEntity.badRequest().body(ApiResponses.fail(
                    "未知的操作方定义，已拒绝：" + required));
        }
        if (OrderStateMachine.ACTOR_ADMIN.equals(required) && !AuthContext.isAdmin()) {
            return ResponseEntity.status(403).body(ApiResponses.fail("该操作只能由平台管理员发起"));
        }

        if (OrderStateMachine.DISPUTED.equals(target) || OrderStateMachine.DISPUTED.equals(current))
            return ResponseEntity.status(409).body(ApiResponses.fail("请通过纠纷接口处理仲裁"));
        if (OrderStateMachine.PENDING_PAY.equals(current)&&OrderStateMachine.PAID.equals(target)) {
            if(!TradeUserLocks.enabled(paymentParties.get(order.getBuyerId())))
                return ResponseEntity.status(403).body(ApiResponses.fail("账号不可用"));
            if(!TradeUserLocks.enabled(paymentParties.get(order.getSellerId()))) return sellerUnavailable();
            if(OrderLifecycle.expired(order,LocalDateTime.now()))
                return ResponseEntity.status(409).body(ApiResponses.fail("订单已超时，请重新下单"));
        }
        if(OrderStateMachine.REFUNDING.equals(current)&&(OrderStateMachine.PAID.equals(target)||OrderStateMachine.SHIPPED.equals(target))
            &&!java.util.Objects.equals(order.getRefundOriginStatus(),target))
            return ResponseEntity.status(409).body(ApiResponses.fail("请恢复原履约状态；历史未知订单请人工处理"));
        lifecycle.transitionLocked(order,target,actorId,"用户发起模拟订单状态变更");

        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("status", target);
        extras.put("escrowStatus", order.getEscrowStatus());
        extras.put("paymentMode", "simulation");
        extras.put("escrowDisplay",order.getEscrowDisplay());
        extras.put("expiresAt", order.getExpiresAt());
        extras.put("paymentRemainingSeconds", order.getPaymentRemainingSeconds());
        return ResponseEntity.ok(ApiResponses.ok(
                "订单状态已更新为「" + target + "」", extras));
    }
    private ResponseEntity<Map<String,Object>> sellerUnavailable() {
        Map<String,Object> body=ApiResponses.fail("卖家账号暂不可交易，无法下单或模拟付款；已有待付款订单可取消");
        body.put("code","SELLER_UNAVAILABLE");
        return ResponseEntity.status(409).body(body);
    }

}
