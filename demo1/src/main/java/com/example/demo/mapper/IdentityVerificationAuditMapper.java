package com.example.demo.mapper;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.*;
import com.example.demo.entity.IdentityAuditRecord;

@Mapper
public interface IdentityVerificationAuditMapper {
    @Insert("INSERT INTO identity_verification_audit(user_id,reviewer_id,approved,reviewed_at,identity_data_version) "
          + "VALUES(#{userId},#{reviewerId},#{approved},#{reviewedAt},0)")
    @Options(useGeneratedKeys=true,keyProperty="id")
    int appendEmpty(IdentityAuditRecord row);
    @Select("SELECT id FROM identity_verification_audit WHERE identity_data_version=0 ORDER BY id LIMIT 100")
    List<Long> findLegacyIds();
    @Select("SELECT id,user_id,reviewer_id,approved,evidence_reference,reviewed_at,identity_data_version,evidence_redacted_at "
            +"FROM identity_verification_audit WHERE id=#{id} FOR UPDATE")
    IdentityAuditRecord findForUpdate(@Param("id")Long id);
    @Update("UPDATE identity_verification_audit SET evidence_reference=#{cipher},identity_data_version=1 "
            +"WHERE id=#{id} AND identity_data_version=0")
    int migrate(@Param("id")Long id,@Param("cipher")String cipher);
    @Select("SELECT id,user_id,reviewer_id,approved,evidence_reference,reviewed_at,identity_data_version,evidence_redacted_at "
            +"FROM identity_verification_audit WHERE user_id=#{id} ORDER BY id DESC LIMIT #{limit} OFFSET #{offset}")
    List<IdentityAuditRecord> history(@Param("id")Long id,@Param("limit")int limit,@Param("offset")long offset);
    @Select("SELECT COUNT(*) FROM identity_verification_audit WHERE user_id=#{id}")
    long countByUser(@Param("id")Long id);
    @Update("UPDATE identity_verification_audit SET evidence_reference=NULL,evidence_redacted_at=NOW(6) "
            +"WHERE identity_data_version=1 AND evidence_reference IS NOT NULL AND reviewed_at<=#{cutoff} ORDER BY id LIMIT 100")
    int redactOldEvidence(@Param("cutoff")LocalDateTime cutoff);
}
