package com.example.demo.entity;

import java.time.LocalDateTime;

/** 商品审核记录：管理员每次「通过 / 驳回」留一条，便于追溯。 */
public class GoodsAuditLog {
    public static final String ACTION_APPROVE = "通过";
    public static final String ACTION_REJECT = "驳回";

    private Long id;
    private Long goodsId;
    private Long adminId;
    private String action;
    private String reason;
    private LocalDateTime createdAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getGoodsId() {
        return goodsId;
    }

    public void setGoodsId(Long goodsId) {
        this.goodsId = goodsId;
    }

    public Long getAdminId() {
        return adminId;
    }

    public void setAdminId(Long adminId) {
        this.adminId = adminId;
    }

    public String getAction() {
        return action;
    }

    public void setAction(String action) {
        this.action = action;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
