package com.example.demo.service;

import java.time.LocalDateTime;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import com.example.demo.entity.Order;
import com.example.demo.entity.Goods;
import com.example.demo.mapper.GoodsMapper;
import com.example.demo.mapper.OrderMapper;
import com.example.demo.mapper.OrderEventMapper;
import com.example.demo.mapper.UserMapper;

/** All monetary state here is a simulation only. Nothing charges, holds or releases actual funds. */
@Service
public class OrderLifecycle {
    public static final int HOLD_MINUTES=30;
    private final OrderMapper orders;
    private final GoodsMapper goods;
    private final OrderEventMapper events;
    private final GoodsIndexSync index;
    private final UserMapper users;
    public OrderLifecycle(OrderMapper orders,GoodsMapper goods,OrderEventMapper events,GoodsIndexSync index,UserMapper users) {
        this.orders=orders;this.goods=goods;this.events=events;this.index=index;this.users=users;
    }
    public static boolean terminal(String status) {
        return OrderStateMachine.FINISHED.equals(status)||OrderStateMachine.REFUNDED.equals(status)||OrderStateMachine.CANCELLED.equals(status);
    }
    public static boolean expired(Order order,LocalDateTime now) {
        return order.getCreatedAt()==null||!now.isBefore(order.getCreatedAt().plusMinutes(HOLD_MINUTES));
    }

    /** Dismissing a dispute restores only the recorded fulfilment state. Unknown legacy origins
     * must never be assumed to mean shipped (which would incorrectly finish a transaction). */
    public static String disputeSellerRulingTarget(Order order) {
        if(order==null || !OrderStateMachine.DISPUTED.equals(order.getStatus()))return null;
        if(OrderStateMachine.SHIPPED.equals(order.getDisputeOriginStatus()))return OrderStateMachine.FINISHED;
        if(OrderStateMachine.REFUNDING.equals(order.getDisputeOriginStatus())) {
            String origin=order.getRefundOriginStatus();
            if(OrderStateMachine.PAID.equals(origin)||OrderStateMachine.SHIPPED.equals(origin))return origin;
        }
        return null;
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void created(Order order) {
        events.append(order.getId(),order.getBuyerId(),null,order.getStatus(),order.getEscrowStatus(),
            order.getGoodsPrice(),"SIMULATED_ORDER","订单预订，不涉及真实资金",LocalDateTime.now());
        index.enqueue(order.getGoodsId());
    }

    /** Caller has locked this order with SELECT FOR UPDATE and validated the actor.
     * Initial payment callers must acquire both user rows in ID order before the order lock. */
    @Transactional(propagation=Propagation.MANDATORY)
    public void transitionLocked(Order order,String target,Long actorId,String reason) {
        String current=order.getStatus();
        if (!OrderStateMachine.canTransfer(current,target))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"订单状态已变化");
        LocalDateTime now=LocalDateTime.now();
        if(OrderStateMachine.REFUNDING.equals(current)&&(OrderStateMachine.PAID.equals(target)||OrderStateMachine.SHIPPED.equals(target))) {
            if(!java.util.Objects.equals(order.getRefundOriginStatus(),target))
                throw new ResponseStatusException(HttpStatus.CONFLICT,"不能把未发货订单错误恢复为已发货；历史订单请申请人工仲裁");
            order.setRefundOriginStatus(null);
        }
        if(OrderStateMachine.DISPUTED.equals(current)&&!OrderStateMachine.REFUNDED.equals(target)) {
            String permitted=disputeSellerRulingTarget(order);
            if(permitted==null||!permitted.equals(target))throw new ResponseStatusException(HttpStatus.CONFLICT,"纠纷裁定不得错误改变履约状态");
            order.setRefundOriginStatus(null);order.setDisputeOriginStatus(null);
        }
        if(OrderStateMachine.REFUNDING.equals(target)) order.setRefundOriginStatus(current);
        if(OrderStateMachine.DISPUTED.equals(target)) order.setDisputeOriginStatus(current);
        if (OrderStateMachine.PENDING_PAY.equals(current)&&OrderStateMachine.PAID.equals(target)) {
            // Reentrant seller-row lock in the authorized payment transaction is defense
            // in depth against an accidental new internal paid transition bypass.
            if(!TradeUserLocks.enabled(users.findByIdForUpdate(order.getSellerId())))
                throw new ResponseStatusException(HttpStatus.CONFLICT,"卖家账号暂不可交易，无法模拟付款");
            if (expired(order,now)) throw new ResponseStatusException(HttpStatus.CONFLICT,"订单已超时，请重新下单");
            if (goods.changeStatus(order.getGoodsId(),Goods.STATUS_RESERVED,Goods.STATUS_SOLD)!=1)
                throw new ResponseStatusException(HttpStatus.CONFLICT,"商品状态已变化");
            order.setPaidAt(now);
        }
        if (terminal(target)) order.setSettledAt(now);
        order.setStatus(target);
        order.setEscrowStatus(OrderStateMachine.escrowOf(target));
        if (orders.updateTransition(order,current)!=1)
            throw new ResponseStatusException(HttpStatus.CONFLICT,"订单状态已变化");
        if (OrderStateMachine.CANCELLED.equals(target) || OrderStateMachine.REFUNDED.equals(target)) {
            // Do not overwrite an item independently moved to a different state. Only this active order can own it.
            goods.changeStatus(order.getGoodsId(),OrderStateMachine.CANCELLED.equals(target)?Goods.STATUS_RESERVED:Goods.STATUS_SOLD,Goods.STATUS_ON_SALE);
            index.enqueue(order.getGoodsId());
        } else if (OrderStateMachine.PENDING_PAY.equals(current)&&OrderStateMachine.PAID.equals(target)) {
            index.enqueue(order.getGoodsId());
        }
        events.append(order.getId(),actorId,current,target,order.getEscrowStatus(),
            order.getGoodsPrice(),"SIMULATED_TRANSITION",reason,now);
    }
}
