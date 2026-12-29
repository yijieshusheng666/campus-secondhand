package com.example.demo.service;

import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;
import com.example.demo.mapper.StatsMapper;

/** Bounded review-priority signals, not automatic sanctions. */
@Component
public class TradeRiskMonitor {
    private final StatsMapper stats;
    public TradeRiskMonitor(StatsMapper stats){this.stats=stats;}
    @Scheduled(fixedDelay=3600000,initialDelay=120000)
    public void scan(){
        int repeated=stats.repeatedTradingPairs().size(),cancelled=stats.pendingReservationAbuse().size(),adverse=stats.adverseRulingPatterns().size();
        if(repeated+cancelled+adverse>0)org.slf4j.LoggerFactory.getLogger(getClass()).warn(
            "Trade risk review queue: repeated pairs={}, cancelled-order patterns={}, adverse-ruling patterns={}",repeated,cancelled,adverse);
    }
}
