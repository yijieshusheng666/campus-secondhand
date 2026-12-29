package com.example.demo.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.LocalDateTime;

/**
 * 用户。角色只有 user / admin 两种；
 * 买家、卖家不是账号角色，而是同一普通用户在交易中的身份。
 */
public class User {
    private Long id;

    private String username;
    @JsonIgnore
    private String stuid;
    @JsonIgnore
    private String password;

    // B1 学号实名：真实姓名 + 认证状态（老数据为 null，按未认证处理）
    @JsonIgnore
    private String realName;
    private Boolean verified;
    private LocalDateTime verifiedAt;
    private String verificationStatus = "NONE";
    private LocalDateTime verificationSubmittedAt;
    @JsonIgnore
    private Long verificationReviewedBy;
    private LocalDateTime verificationReviewedAt;
    @JsonIgnore
    private String verificationEvidence;
    private boolean mustChangePassword;
    @JsonIgnore private int identityDataVersion;
    @JsonIgnore private LocalDateTime identityRedactedAt;
    @JsonIgnore private LocalDateTime disabledAt;
    public int getIdentityDataVersion(){return identityDataVersion;}
    public void setIdentityDataVersion(int value){identityDataVersion=value;}
    public LocalDateTime getIdentityRedactedAt(){return identityRedactedAt;}
    public void setIdentityRedactedAt(LocalDateTime value){identityRedactedAt=value;}
    public LocalDateTime getDisabledAt(){return disabledAt;}
    public void setDisabledAt(LocalDateTime value){disabledAt=value;}

    public String getVerificationStatus() { return verificationStatus == null ? "NONE" : verificationStatus; }
    public void setVerificationStatus(String value) { this.verificationStatus=value; }
    public LocalDateTime getVerificationSubmittedAt() { return verificationSubmittedAt; }
    public void setVerificationSubmittedAt(LocalDateTime value) { this.verificationSubmittedAt=value; }
    public LocalDateTime getVerificationReviewedAt() { return verificationReviewedAt; }
    public void setVerificationReviewedAt(LocalDateTime value) { this.verificationReviewedAt=value; }
    public Long getVerificationReviewedBy() { return verificationReviewedBy; }
    public void setVerificationReviewedBy(Long value) { this.verificationReviewedBy=value; }
    public String getVerificationEvidence() { return verificationEvidence; }
    public void setVerificationEvidence(String value) { this.verificationEvidence=value; }
    public boolean getMustChangePassword() { return mustChangePassword; }
    public void setMustChangePassword(boolean value) { this.mustChangePassword=value; }


    // B4 纠纷仲裁：只有 role = admin 的账号可以进入管理端
    private String role;

    // 头像：只允许用内置的 4 张（白名单见 UserController.AVATARS），为空时前端回退成昵称首字
    private String avatar;

    // 账号状态：被管理员禁用后不能登录，已签发的 token 也会在拦截器里失效
    private Boolean enabled = true;

    private LocalDateTime createdAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getStuid() {
        return stuid;
    }

    public void setStuid(String stuid) {
        this.stuid = stuid;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public String getRealName() {
        return realName;
    }

    public void setRealName(String realName) {
        this.realName = realName;
    }

    public Boolean getVerified() {
        return Boolean.TRUE.equals(verified) && "APPROVED".equals(getVerificationStatus());
    }

    public void setVerified(Boolean verified) {
        this.verified = verified;
    }

    public LocalDateTime getVerifiedAt() {
        return verifiedAt;
    }

    public void setVerifiedAt(LocalDateTime verifiedAt) {
        this.verifiedAt = verifiedAt;
    }

    /** 老数据 role 为 null，一律按普通用户处理。 */
    public String getRole() {
        return role == null ? "user" : role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    /** 内置头像 key（avatar-1..4）；没选过为 null，前端按昵称首字显示。 */
    public String getAvatar() {
        return avatar;
    }

    public void setAvatar(String avatar) {
        this.avatar = avatar;
    }

    /** 老数据 enabled 为 null，按启用处理。 */
    public Boolean getEnabled() {
        return Boolean.TRUE.equals(enabled);
    }

    public void setEnabled(Boolean enabled) {
        this.enabled = Boolean.TRUE.equals(enabled);
    }

    public boolean isAdmin() {
        return "admin".equals(getRole());
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
