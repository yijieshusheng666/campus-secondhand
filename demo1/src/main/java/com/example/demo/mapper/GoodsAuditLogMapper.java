package com.example.demo.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.example.demo.entity.GoodsAuditLog;

@Mapper
public interface GoodsAuditLogMapper {

    int insert(GoodsAuditLog log);

    List<GoodsAuditLog> findByGoodsId(@Param("goodsId") Long goodsId);
}
