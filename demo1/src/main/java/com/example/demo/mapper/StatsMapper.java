package com.example.demo.mapper;

import java.util.List;
import java.util.Map;

import org.apache.ibatis.annotations.Mapper;

/** 管理端平台数据统计用的聚合查询。 */
@Mapper
public interface StatsMapper {

    long countUsers();

    long countVerifiedUsers();

    long countCategories();

    List<Map<String, Object>> goodsByCategory();

    List<Map<String, Object>> goodsByStatus();

    List<Map<String, Object>> ordersByStatus();

    Map<String, Object> orderSummary();

    Map<String, Object> goodsPriceSummary();
    List<Map<String,Object>> repeatedTradingPairs();
    List<Map<String,Object>> pendingReservationAbuse();
    List<Map<String,Object>> adverseRulingPatterns();
}
