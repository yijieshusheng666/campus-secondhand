package com.example.demo.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.example.demo.entity.GoodsAuditLog;

@Mapper
public interface GoodsAuditLogMapper {

    int insert(GoodsAuditLog log);

    List<GoodsAuditLog> findGoodsPage(@Param("goodsId") Long goodsId,@Param("limit") int limit,@Param("offset") long offset);

    @Deprecated default List<GoodsAuditLog> findByGoodsId(Long goodsId){return findGoodsPage(goodsId,100,0); }
}
