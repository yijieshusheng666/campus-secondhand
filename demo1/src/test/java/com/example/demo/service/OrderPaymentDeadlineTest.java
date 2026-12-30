package com.example.demo.service;

import com.example.demo.entity.Order;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import static org.junit.jupiter.api.Assertions.*;

class OrderPaymentDeadlineTest {
    @Test void serverTimeControlsRemainingReservation() {
        Order order=new Order();
        LocalDateTime start=LocalDateTime.of(2026,12,30,12,0);
        order.setStatus(OrderStateMachine.PENDING_PAY);
        order.setCreatedAt(start);
        assertEquals(1800L,order.paymentRemainingSecondsAt(start));
        assertEquals(1L,order.paymentRemainingSecondsAt(start.plusMinutes(30).minusNanos(1)));
        assertEquals(0L,order.paymentRemainingSecondsAt(start.plusMinutes(30)));
        assertEquals(0L,order.paymentRemainingSecondsAt(start.plusMinutes(31)));
        order.setStatus(OrderStateMachine.PAID);
        assertNull(order.paymentRemainingSecondsAt(start));
        order.setStatus(OrderStateMachine.PENDING_PAY);
        order.setCreatedAt(null);
        assertEquals(0L,order.paymentRemainingSecondsAt(start));
    }

    @Test void rulingCanRestoreOnlyRecordedSource() {
        Order order=new Order();
        order.setStatus(OrderStateMachine.DISPUTED);
        assertNull(OrderLifecycle.disputeSellerRulingTarget(order));
        order.setDisputeOriginStatus(OrderStateMachine.REFUNDING);
        assertNull(OrderLifecycle.disputeSellerRulingTarget(order));
        order.setRefundOriginStatus(OrderStateMachine.PAID);
        assertEquals(OrderStateMachine.PAID,OrderLifecycle.disputeSellerRulingTarget(order));
        order.setRefundOriginStatus(OrderStateMachine.SHIPPED);
        assertEquals(OrderStateMachine.SHIPPED,OrderLifecycle.disputeSellerRulingTarget(order));
        order.setDisputeOriginStatus(OrderStateMachine.SHIPPED);
        assertEquals(OrderStateMachine.FINISHED,OrderLifecycle.disputeSellerRulingTarget(order));
    }
}
