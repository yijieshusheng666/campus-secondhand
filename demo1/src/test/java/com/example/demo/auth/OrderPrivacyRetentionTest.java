package com.example.demo.auth;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.util.List;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;
import com.example.demo.mapper.OrderMapper;
import com.example.demo.service.OrderPrivacy;

class OrderPrivacyRetentionTest {
    private static final String KEY="AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
    @Test void defaultNeverAutomaticallyRedacts(){
        OrderMapper orders=mock(OrderMapper.class);
        when(orders.findLegacyPrivateIds()).thenReturn(List.of());
        new OrderPrivacy(orders,mock(TransactionTemplate.class),KEY,0).maintain();
        verify(orders,never()).purgeTerminalPrivate(any());
    }
    @Test void configuredCutoffOnlyAndInvalidPoliciesRejected(){
        OrderMapper orders=mock(OrderMapper.class);
        when(orders.findLegacyPrivateIds()).thenReturn(List.of());
        LocalDateTime lower=LocalDateTime.now().minusDays(30);
        new OrderPrivacy(orders,mock(TransactionTemplate.class),KEY,30).maintain();
        verify(orders).purgeTerminalPrivate(argThat(t->!t.isBefore(lower)&&!t.isAfter(lower.plusSeconds(5))));
        assertThrows(IllegalArgumentException.class,()->new OrderPrivacy(orders,mock(TransactionTemplate.class),KEY,-1));
    }
}
