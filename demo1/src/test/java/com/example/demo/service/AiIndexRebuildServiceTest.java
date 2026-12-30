package com.example.demo.service;

import com.example.demo.entity.Goods;
import com.example.demo.mapper.GoodsMapper;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiIndexRebuildServiceTest {
    @Test void snapshotCommitsBeforeHttpUnderSameMutationLock() {
        AiClient ai = mock(AiClient.class);
        GoodsMapper goods = mock(GoodsMapper.class);
        PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
        var txStatus = new SimpleTransactionStatus();
        Object lock = new Object();
        Goods row = new Goods(); row.setSellerEnabled(true);
        row.setId(7L); row.setTitle("商品"); row.setPrice(BigDecimal.TEN); row.setStatus(Goods.STATUS_ON_SALE);
        when(ai.indexMutationLock()).thenReturn(lock);
        when(tx.getTransaction(any(TransactionDefinition.class))).thenAnswer(invocation -> {
            TransactionDefinition definition = invocation.getArgument(0);
            assertTrue(definition.isReadOnly());
            assertEquals(TransactionDefinition.ISOLATION_REPEATABLE_READ, definition.getIsolationLevel());
            assertTrue(Thread.holdsLock(lock));
            return txStatus;
        });
        when(goods.findByStatusPage(Goods.STATUS_ON_SALE, 200, 0)).thenAnswer(invocation -> {
            assertTrue(Thread.holdsLock(lock));
            return List.of(row);
        });
        when(ai.rebuildIndex(anyList())).thenAnswer(invocation -> {
            assertTrue(Thread.holdsLock(lock));
            verify(tx).commit(txStatus);
            List<Map<String,Object>> items = invocation.getArgument(0);
            assertEquals(7L, items.get(0).get("goodsId"));
            return true;
        });
        assertEquals(new AiIndexRebuildService.Result(true, 1),
                new AiIndexRebuildService(ai, goods, tx).rebuild());
        InOrder ordered = inOrder(tx, goods, ai);
        ordered.verify(tx).getTransaction(any(TransactionDefinition.class));
        ordered.verify(goods).findByStatusPage(Goods.STATUS_ON_SALE, 200, 0);
        ordered.verify(tx).commit(txStatus);
        ordered.verify(ai).rebuildIndex(anyList());
    }
}
