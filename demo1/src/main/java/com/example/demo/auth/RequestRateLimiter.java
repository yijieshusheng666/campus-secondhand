package com.example.demo.auth;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import org.springframework.stereotype.Component;

/**
 * Bounded, atomic single-process fixed-window guard. A full table denies new buckets rather
 * than allowing unlimited attempts. Scale-out requires a shared, distributed ingress limiter.
 */
@Component
public class RequestRateLimiter {
    private record Bucket(long deadline, int used) {}
    public record Limit(String key,int max,Duration window) {}
    private final Map<String,Bucket> buckets=new HashMap<>();
    private final LongSupplier nanoTime;
    private final int maxBuckets;
    private long lastSweep;
    public RequestRateLimiter() { this(System::nanoTime, 40000); }
    RequestRateLimiter(LongSupplier nanoTime, int maxBuckets) {
        this.nanoTime=nanoTime; this.maxBuckets=maxBuckets; this.lastSweep=nanoTime.getAsLong();
    }
    /** Returns zero when admitted, otherwise minimum retry-after seconds (rounded up). */
    public int acquire(String key, int limit, Duration window) {
        return acquireAll(new Limit(key,limit,window));
    }

    /** Multiple limits form one admission decision, so denied callers cannot drain a global budget. */
    public synchronized int acquireAll(Limit... limits) {
        long now=nanoTime.getAsLong();
        if (now-lastSweep >= Duration.ofSeconds(30).toNanos()) {
            buckets.entrySet().removeIf(e->now-e.getValue().deadline()>=0);
            lastSweep=now;
        }
        Map<String,Bucket> updates=new HashMap<>();
        int newKeys=0;
        int retry=0;
        for(Limit limit:limits) {
            if(updates.containsKey(limit.key()))throw new IllegalArgumentException("Duplicate limit key");
            Bucket current=buckets.get(limit.key());
            if(current==null || now-current.deadline()>=0) {
                if(current==null)newKeys++;
                updates.put(limit.key(),new Bucket(now+limit.window().toNanos(),1));
            } else if(current.used()>=limit.max()) {
                retry=Math.max(retry,Math.max(1,(int)((current.deadline()-now+999_999_999L)/1_000_000_000L)));
            } else updates.put(limit.key(),new Bucket(current.deadline(),current.used()+1));
        }
        if(retry>0)return retry;
        if(buckets.size()+newKeys>maxBuckets)return 30;
        buckets.putAll(updates);
        return 0;
    }
    public synchronized void reset(String key) { buckets.remove(key); }
}
