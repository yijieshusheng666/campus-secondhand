package com.example.demo.mapper;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import com.example.demo.entity.User;

@Mapper
public interface UserMapper {
    User findById(@Param("id") Long id);
    Boolean findEnabledById(@Param("id") Long id);
    User findByIdForUpdate(@Param("id") Long id);
    User findByStuid(@Param("stuid") String stuid);
    User findByStuidForUpdate(@Param("stuid") String stuid);
    List<User> findAll();

    default List<User> search(String kw, String role, Boolean verified, int limit) {
        return searchPage(kw,role,verified,limit,0L);
    }
    List<User> searchPage(@Param("kw") String kw,@Param("role") String role,
                         @Param("verified") Boolean verified,@Param("limit") int limit,
                         @Param("offset") long offset);
    long countSearch(@Param("kw") String kw,@Param("role") String role,@Param("verified") Boolean verified);

    int insert(User user);
    // Independent narrow updates prevent a stale profile edit restoring password/role/verification.
    int updateProfile(@Param("id") Long id,@Param("username") String username,@Param("avatar") String avatar);
    int updatePassword(@Param("id") Long id,@Param("password") String password,
                       @Param("mustChangePassword") boolean mustChangePassword);
    int updateRole(@Param("id") Long id,@Param("role") String role);
    int updateEnabled(@Param("id") Long id,@Param("enabled") boolean enabled);
    int submitVerification(@Param("id") Long id,@Param("realName") String realName,
                           @Param("submittedAt") LocalDateTime submittedAt);
    int reviewVerification(@Param("id") Long id,@Param("verified") boolean verified,
                           @Param("status") String status,@Param("reviewedBy") Long reviewedBy,
                           @Param("evidence") String evidence,@Param("verifiedAt") LocalDateTime verifiedAt);
    List<Long> findLegacyIdentityIds();
    int migrateIdentity(@Param("id")Long id,@Param("name")String name,@Param("evidence")String evidence);
    int withdrawIdentity(@Param("id")Long id);
    int redactUnapproved(@Param("cutoff")LocalDateTime cutoff);
    int redactDisabled(@Param("cutoff")LocalDateTime cutoff);
    int redactOldReviewEvidence(@Param("cutoff")LocalDateTime cutoff);
    long countAll();
    long countVerified();
    long countAdmins();
    List<Long> lockActiveAdminIds();
}
