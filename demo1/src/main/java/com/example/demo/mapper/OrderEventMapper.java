package com.example.demo.mapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.*;

@Mapper
public interface OrderEventMapper {
    @Insert("INSERT INTO order_state_events(order_id,actor_id,previous_status,target_status,escrow_status,amount,event_type,reason,occurred_at) "
           + "VALUES(#{orderId},#{actorId},#{from},#{to},#{escrow},#{amount},#{kind},#{reason},#{now})")
    int append(@Param("orderId") Long orderId,@Param("actorId") Long actorId,@Param("from") String from,
               @Param("to") String to,@Param("escrow") String escrow,@Param("amount") BigDecimal amount,
               @Param("kind") String kind,@Param("reason") String reason,@Param("now") LocalDateTime now);

    @Select("SELECT id,actor_id AS actorId,previous_status AS previousStatus,target_status AS targetStatus, "
          + "escrow_status AS escrowStatus,amount,event_type AS eventType,reason,occurred_at AS occurredAt "
          + "FROM order_state_events WHERE order_id=#{orderId} ORDER BY id LIMIT 100")
    List<Map<String,Object>> list(@Param("orderId")Long orderId);
}
