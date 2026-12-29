package com.example.demo.service;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.example.demo.mapper.ReviewMapper;
import com.example.demo.mapper.DisputeMapper;

/** Credit uses verified unique counterparties, shrinkage towards a neutral prior and adverse rulings. */
@Service
public class CreditService {
    public static final int BASE_SCORE=60;
    private final ReviewMapper reviews;
    private final DisputeMapper disputes;
    public CreditService(ReviewMapper reviews,DisputeMapper disputes){this.reviews=reviews;this.disputes=disputes;}
    private Number num(Map<String,Object> values,String key) {
        Object v=values==null?null:values.get(key);
        return v instanceof Number n?n:0;
    }
    public int scoreOf(Long userId){return ((Number)summaryOf(userId).get("creditScore")).intValue();}
    public Map<String,Object> summaryOf(Long userId) {
        Map<String,Object> result=new LinkedHashMap<>();
        long count=userId==null?0:reviews.countByRevieweeId(userId);
        Double avg=count==0?null:reviews.avgScoreByRevieweeId(userId);
        Map<String,Object> trust=userId==null?Map.of():reviews.trustedSummary(userId);
        long peers=num(trust,"peer_count").longValue();
        double peerAverage=peers==0?3:num(trust,"peer_avg").doubleValue();
        long negative=userId==null?0:disputes.countAdverseRulings(userId);
        // Five neutral prior votes reduce score manipulation by new/repeated counterparties.
        double posterior=(15+peerAverage*peers)/(5+peers);
        double score=BASE_SCORE+(posterior-3)*15+Math.min(peers,10)-Math.min(30,negative*8);
        int bounded=(int)Math.max(0,Math.min(100,Math.round(score)));
        result.put("creditScore",bounded);
        result.put("avgScore",avg==null?0:Math.round(avg*10)/10.0);
        result.put("reviewCount",count);
        result.put("trustedCounterparties",peers);
        result.put("adverseRulings",negative);
        result.put("creditLevel",peers==0&&negative==0?"新用户":bounded>=90?"信用优秀":bounded>=75?"信用良好":bounded>=60?"信用一般":"信用偏低");
        return result;
    }
}
