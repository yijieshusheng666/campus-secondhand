package com.example.demo.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 求购需求（C1）。与商品方向相反：先有需求，再由系统反向去找在售的商品。
 */
public class Wanted {

    public static final String STATUS_OPEN = "进行中";
    public static final String STATUS_CLOSED = "已关闭";

    private Long id;

    private Long userId;
    private String userName;
    private String title;
    private String category;

    /** 预算上限，可为空表示不限 */
    private BigDecimal maxPrice;

    private String description;
    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime closedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public String getUserName() {
        return userName;
    }

    public void setUserName(String userName) {
        this.userName = userName;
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

    public BigDecimal getMaxPrice() {
        return maxPrice;
    }

    public void setMaxPrice(BigDecimal maxPrice) {
        this.maxPrice = maxPrice;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getStatus() {
        return status == null ? STATUS_OPEN : status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getClosedAt() {
        return closedAt;
    }

    public void setClosedAt(LocalDateTime closedAt) {
        this.closedAt = closedAt;
    }
}
