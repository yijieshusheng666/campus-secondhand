package com.example.demo.service;

import java.time.LocalDateTime;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import com.example.demo.mapper.OrderMapper;
import com.example.demo.entity.Order;

@Component
public class OrderExpiry {
    private final OrderMapper orders;
    private final OrderLifecycle lifecycle;
    private final TransactionTemplate tx;
    public OrderExpiry(OrderMapper orders,OrderLifecycle lifecycle,TransactionTemplate tx) {
        this.orders=orders;this.lifecycle=lifecycle;this.tx=tx;
    }
    @Scheduled(fixedDelay=60000,initialDelay=10000)
    public void expire() {
        LocalDateTime cutoff=LocalDateTime.now().minusMinutes(OrderLifecycle.HOLD_MINUTES);
        for (Long id:orders.expiredPendingIds(cutoff)) {
            try {
                tx.executeWithoutResult(status->{
                    Order order=orders.findByIdForUpdate(id);
                    if(order==null||!OrderStateMachine.PENDING_PAY.equals(order.getStatus())
                        ||!OrderLifecycle.expired(order,LocalDateTime.now())) return;
                    lifecycle.transitionLocked(order,OrderStateMachine.CANCELLED,null,"系统自动关闭超时订单");
                });
            } catch (RuntimeException ex) {
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("Order {} expiry retry needed",id);
            }
        }
    }
}
