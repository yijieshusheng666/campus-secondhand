package com.example.demo.auth;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class RequestRateLimiterTest {
    @Test void concurrentAttemptsCannotOverrunQuota() throws Exception {
        RequestRateLimiter limiter=new RequestRateLimiter();
        ExecutorService pool=Executors.newFixedThreadPool(12);
        try {
            java.util.List<Future<Integer>> outcomes=new java.util.ArrayList<>();
            for(int i=0;i<80;i++)outcomes.add(pool.submit(()->limiter.acquire("same-user",5,Duration.ofMinutes(10))));
            int allowed=0;
            for(Future<Integer> result:outcomes)if(result.get()==0)allowed++;
            assertEquals(5,allowed);
        } finally {pool.shutdownNow();}
    }
    @Test void expiryAndCapacityFailClosed() {
        AtomicLong now=new AtomicLong();
        RequestRateLimiter limiter=new RequestRateLimiter(now::get,2);
        Duration minute=Duration.ofMinutes(1);
        assertEquals(0,limiter.acquire("a",1,minute));
        assertEquals(60,limiter.acquire("a",1,minute));
        assertEquals(0,limiter.acquire("b",1,minute));
        assertTrue(limiter.acquire("c",1,minute)>0);
        now.set(Duration.ofMinutes(1).toNanos());
        assertEquals(0,limiter.acquire("c",1,minute));
        limiter.reset("c");
        assertEquals(0,limiter.acquire("c",1,minute));
    }
    @Test void rejectedUserDoesNotConsumeSharedBudget() {
        RequestRateLimiter limiter=new RequestRateLimiter();
        Duration minute=Duration.ofMinutes(1);
        RequestRateLimiter.Limit global=new RequestRateLimiter.Limit("global",2,minute);
        RequestRateLimiter.Limit first=new RequestRateLimiter.Limit("user-one",1,minute);
        RequestRateLimiter.Limit second=new RequestRateLimiter.Limit("user-two",1,minute);
        assertEquals(0,limiter.acquireAll(global,first));
        for(int i=0;i<20;i++)assertTrue(limiter.acquireAll(global,first)>0);
        assertEquals(0,limiter.acquireAll(global,second),"Another caller keeps the unused global allowance");
        assertTrue(limiter.acquireAll(global,new RequestRateLimiter.Limit("user-three",1,minute))>0);
    }
}
