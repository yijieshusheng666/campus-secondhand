package com.example.demo.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 商品。状态流转：
 * 待审核（发布/编辑后）→ 在售（管理员审核通过）→ 已下架（作者下架）→ 在售（重新上架）
 * 管理员驳回 → 未通过；下单后被锁定 → 已售。
 */
public class Goods {

    public static final String STATUS_PENDING = "待审核";
    public static final String STATUS_ON_SALE = "在售";
    public static final String STATUS_OFF = "已下架";
    public static final String STATUS_RESERVED = "已预订";
    public static final String STATUS_SOLD = "已售";
    public static final String STATUS_REJECTED = "未通过";

    private Long id;

    private String title;
    private String category;
    private BigDecimal price;
    private String description;
    private Long userId;

    private String status = STATUS_ON_SALE;

    // Read-only seller eligibility from the authoritative user row. Unknown is not public.
    private Boolean sellerEnabled;

    @com.fasterxml.jackson.annotation.JsonIgnore
    public Boolean getSellerEnabled() { return sellerEnabled; }
    public void setSellerEnabled(Boolean value) { sellerEnabled = value; }
    public boolean isPubliclyPurchasable() {
        return STATUS_ON_SALE.equals(getStatus()) && Boolean.TRUE.equals(sellerEnabled);
    }

    // C2 校园场景：教材类商品关联的课程号 / 课程名，用于按课程找教材
    private String courseCode;

    // 审核驳回原因（仅「未通过」时有值）
    private String rejectReason;

    private LocalDateTime createdAt;

    // 商品配图（由 MyBatis 的结果映射一次查出，避免 N+1）
    private List<GoodsImage> images = new ArrayList<>();

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getCategory() {
        return category;
    }

    public void setCategory(String category) {
        this.category = category;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public void setPrice(BigDecimal price) {
        this.price = price;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public String getStatus() {
        return status == null ? STATUS_PENDING : status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getCourseCode() {
        return courseCode;
    }

    public void setCourseCode(String courseCode) {
        this.courseCode = courseCode;
    }

    public String getRejectReason() {
        return rejectReason;
    }

    public void setRejectReason(String rejectReason) {
        this.rejectReason = rejectReason;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public List<GoodsImage> getImages() {
        return images == null ? new ArrayList<>() : images;
    }

    public void setImages(List<GoodsImage> images) {
        this.images = images == null ? new ArrayList<>() : images;
    }
}
