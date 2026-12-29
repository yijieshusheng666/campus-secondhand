package com.example.demo.mapper;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.*;

@Mapper
public interface AuthSessionMapper {
    @Insert("INSERT INTO auth_sessions (jti, user_id, expires_at) VALUES (#{jti},#{userId},#{expiresAt})")
    int insert(@Param("jti") String jti, @Param("userId") Long userId, @Param("expiresAt") LocalDateTime expiresAt);

    @Select("SELECT COUNT(*) FROM auth_sessions WHERE jti=#{jti} AND user_id=#{userId} AND expires_at > #{now}")
    int isActive(@Param("jti") String jti, @Param("userId") Long userId, @Param("now") LocalDateTime now);

    @Delete("DELETE FROM auth_sessions WHERE jti=#{jti} AND user_id=#{userId}")
    int delete(@Param("jti") String jti, @Param("userId") Long userId);

    @Delete("DELETE FROM auth_sessions WHERE user_id=#{userId}")
    int deleteByUserId(@Param("userId") Long userId);

    @Delete("DELETE FROM auth_sessions WHERE expires_at <= #{now}")
    int deleteExpired(@Param("now") LocalDateTime now);
}
