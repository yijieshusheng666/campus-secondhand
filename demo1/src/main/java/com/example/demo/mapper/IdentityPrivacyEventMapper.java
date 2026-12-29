package com.example.demo.mapper;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.*;
@Mapper
public interface IdentityPrivacyEventMapper {
    @Insert("INSERT INTO identity_privacy_events(user_id,actor_id,action,occurred_at) VALUES(#{userId},#{actorId},#{action},#{now})")
    int append(@Param("userId")Long userId,@Param("actorId")Long actorId,@Param("action")String action,@Param("now")LocalDateTime now);
    @Select("SELECT COUNT(*) FROM identity_privacy_events WHERE user_id=#{userId} AND actor_id=#{actorId} AND action='REVIEW_DETAIL' AND occurred_at>=#{cutoff}")
    int hasRecentReviewDetail(@Param("userId")Long userId,@Param("actorId")Long actorId,@Param("cutoff")LocalDateTime cutoff);
    @Delete("DELETE FROM identity_privacy_events WHERE action IN ('REVIEW_DETAIL','HISTORY_READ') AND occurred_at<=#{cutoff} ORDER BY id LIMIT 100")
    int purgeOldAccessEvents(@Param("cutoff")LocalDateTime cutoff);
}
