package com.example.demo.service;

import java.time.LocalDateTime;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import com.example.demo.mapper.OrderMapper;
import com.example.demo.mapper.UserMapper;
import com.example.demo.entity.Order;
import com.example.demo.entity.User;

@Component
public class OrderExpiry {
    private final OrderMapper orders;
    private final UserMapper users;
    private final OrderLifecycle lifecycle;
    private final TransactionTemplate tx;
    public OrderExpiry(OrderMapper orders,UserMapper users,OrderLifecycle lifecycle,TransactionTemplate tx) {
        this.orders=orders;this.users=users;this.lifecycle=lifecycle;this.tx=tx;
    }
    @Scheduled(fixedDelay=60000,initialDelay=10000)
    public void expire() {
        LocalDateTime cutoff=LocalDateTime.now().minusMinutes(OrderLifecycle.HOLD_MINUTES);
        for (Long id:orders.pendingIdsToReconcile(cutoff)) {
            try {
                tx.executeWithoutResult(status->{
                    Order observed=orders.findById(id);
                    if(observed==null||!OrderStateMachine.PENDING_PAY.equals(observed.getStatus())) return;
                    // Same seller->order lock direction as new payment. Re-enable is serialized
                    // with this final eligibility check; never cancel a paid or newly eligible order.
                    User seller=users.findByIdForUpdate(observed.getSellerId());
                    Order order=orders.findByIdForUpdate(id);
                    if(order==null||!OrderStateMachine.PENDING_PAY.equals(order.getStatus())) return;
                    boolean expired=OrderLifecycle.expired(order,LocalDateTime.now());
                    if(!expired&&TradeUserLocks.enabled(seller)) return;
                    lifecycle.transitionLocked(order,OrderStateMachine.CANCELLED,null,
                            expired?"系统自动关闭超时订单":"系统自动关闭卖家不可交易的未付款订单");
                });
            } catch (RuntimeException ex) {
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("Order {} pending reconciliation retry needed",id);
            }
        }
    }
}
