package com.example.demo.mapper;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface GoodsIndexOutboxMapper {
    record Entry(Long goodsId, long version, int attempts) {}

    @Insert("INSERT INTO goods_index_outbox(goods_id,available_at) VALUES(#{id},NOW(6)) "
            + "ON DUPLICATE KEY UPDATE version=version+1,attempts=0,available_at=NOW(6)")
    int enqueue(@Param("id") Long id);

    @Insert("INSERT INTO goods_index_outbox(goods_id,available_at) SELECT id,NOW(6) FROM goods WHERE category=#{category} "
            + "ON DUPLICATE KEY UPDATE version=version+1,attempts=0,available_at=NOW(6)")
    int enqueueCategory(@Param("category") String category);

    @Insert("INSERT INTO goods_index_outbox(goods_id,available_at) SELECT id,NOW(6) FROM goods WHERE user_id=#{sellerId} AND status='在售' "
            + "ON DUPLICATE KEY UPDATE version=version+1,attempts=0,available_at=NOW(6)")
    int enqueueSeller(@Param("sellerId") Long sellerId);

    @Select("SELECT goods_id AS goodsId,version,attempts FROM goods_index_outbox WHERE available_at<=NOW(6) "
            + "ORDER BY available_at,goods_id LIMIT 20")
    List<Entry> findDue();

    @Update("UPDATE goods_index_outbox SET available_at=#{until},attempts=attempts+1 WHERE goods_id=#{id} AND version=#{version} AND available_at<=NOW(6)")
    int claim(@Param("id")Long id,@Param("version")long version,@Param("until")LocalDateTime until);

    @Update("UPDATE goods_index_outbox SET available_at='9999-01-01 00:00:00',attempts=0 WHERE goods_id=#{id} AND version=#{version}")
    int acknowledge(@Param("id")Long id,@Param("version")long version);

    @Update("UPDATE goods_index_outbox SET available_at=#{when} WHERE goods_id=#{id} AND version=#{version}")
    int retry(@Param("id")Long id,@Param("version")long version,@Param("when")LocalDateTime when);
}
