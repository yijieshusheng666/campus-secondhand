package com.example.demo.mapper;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.*;

@Mapper
public interface IdentityVerificationAuditMapper {
    @Insert("INSERT INTO identity_verification_audit(user_id,reviewer_id,approved,evidence_reference,reviewed_at) "
          + "VALUES(#{userId},#{reviewerId},#{approved},#{evidence},#{now})")
    int append(@Param("userId")Long userId,@Param("reviewerId")Long reviewerId,@Param("approved")boolean approved,
               @Param("evidence")String evidence,@Param("now")LocalDateTime now);
}
