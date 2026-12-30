package com.example.demo.service;

import java.time.LocalDateTime;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.slf4j.LoggerFactory;
import com.example.demo.mapper.GoodsIndexOutboxMapper;
import com.example.demo.mapper.GoodsMapper;
import com.example.demo.entity.Goods;
import com.example.demo.controller.AiController;

/**
 * Durable, idempotent indexing. Enqueue in the same transaction as a goods mutation;
 * call AI from a scheduled worker with no DB transaction spanning the HTTP request.
 * DB is authoritative; stale AI results are filtered by Java.
 */
@Component
public class GoodsIndexSync {
    private final GoodsIndexOutboxMapper queue;
    private final GoodsMapper goods;
    private final AiClient ai;
    public GoodsIndexSync(GoodsIndexOutboxMapper queue, GoodsMapper goods, AiClient ai) {
        this.queue=queue; this.goods=goods; this.ai=ai;
    }
    public void enqueue(Long id) { queue.enqueue(id); }
    public void enqueueCategory(String category) { queue.enqueueCategory(category); }
    public void enqueueSeller(Long sellerId) { queue.enqueueSeller(sellerId); }

    @Scheduled(fixedDelay=5000, initialDelay=5000)
    public void sync() {
        for (var job : queue.findDue()) {
            if (queue.claim(job.goodsId(),job.version(),LocalDateTime.now().plusMinutes(3))!=1) continue;
            try {
                boolean ok;
                synchronized(ai.indexMutationLock()){
                    Goods current=goods.findById(job.goodsId());
                    ok=current!=null&&current.isPubliclyPurchasable()
                        ?ai.indexGoods(current.getId(),AiController.buildIndexText(current))
                        :ai.removeIndexGoods(job.goodsId());
                }
                if (ok) {
                    // A concurrent edit or late request may have superseded the job. Reconcile again.
                    if (queue.acknowledge(job.goodsId(),job.version())!=1) queue.enqueue(job.goodsId());
                } else backoff(job);
            } catch (RuntimeException ex) {
                LoggerFactory.getLogger(getClass()).warn("Goods index job {} failed; retry scheduled",job.goodsId());
                backoff(job);
            }
        }
    }
    private void backoff(GoodsIndexOutboxMapper.Entry job) {
        long secs=Math.min(600L, 5L << Math.min(7,job.attempts()));
        queue.retry(job.goodsId(),job.version(),LocalDateTime.now().plusSeconds(secs));
    }
}
