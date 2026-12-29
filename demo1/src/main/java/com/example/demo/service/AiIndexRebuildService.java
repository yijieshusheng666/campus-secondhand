package com.example.demo.service;

import com.alibaba.fastjson2.JSON;
import com.example.demo.controller.AiController;
import com.example.demo.entity.Goods;
import com.example.demo.mapper.GoodsMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Bounded consistent MySQL read snapshot, then external atomic index rebuild.
 * Full rebuild is serialized against durable outbox replay within the supported single JVM. */
@Service
public class AiIndexRebuildService {
    private static final int MAX_ITEMS = 10000;
    private final AiClient ai;
    private final GoodsMapper goods;
    private final TransactionTemplate readSnapshot;

    public AiIndexRebuildService(AiClient ai, GoodsMapper goods, PlatformTransactionManager manager) {
        this.ai = ai; this.goods = goods;
        this.readSnapshot = new TransactionTemplate(manager);
        readSnapshot.setReadOnly(true);
        readSnapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        readSnapshot.setTimeout(15);
    }

    public record Result(boolean success, int count) { }

    public Result rebuild() {
        // Outbox takes the same lock BEFORE rereading latest goods state. Changes occurring
        // while this snapshot is being transferred remain in the outbox and replay after rebuild.
        synchronized (ai.indexMutationLock()) {
            List<Map<String,Object>> items = readSnapshot.execute(status -> snapshot());
            if (items == null) throw new AiClient.RequestFailure(503, "商品索引快照暂不可用");
            boolean ok = ai.rebuildIndex(items);
            return new Result(ok, ok ? items.size() : 0);
        }
    }

    private List<Map<String,Object>> snapshot() {
        List<Map<String,Object>> items = new ArrayList<>();
        int bytes = 64;
        int offset = 0;
        while (true) {
            List<Goods> page = goods.findByStatusPage(Goods.STATUS_ON_SALE, 200, offset);
            for (Goods row : page) {
                if (!AiGoodsCandidates.listed(row)) continue;
                if (items.size() == MAX_ITEMS) tooLarge();
                Map<String, Object> item = Map.of("goodsId", row.getId(), "text", AiController.buildIndexText(row));
                bytes += JSON.toJSONString(item).getBytes(StandardCharsets.UTF_8).length + 1;
                if (bytes > AiClient.MAX_JSON_BYTES - 64) tooLarge();
                items.add(item);
            }
            if (page.size() < 200) break;
            offset += page.size();
        }
        return items;
    }
    private static void tooLarge() {
        throw new AiClient.RequestFailure(413, "商品索引超过单次安全重建上限，需迁移至批量分区索引");
    }
}
