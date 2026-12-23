package com.example.demo.entity;

import java.time.LocalDateTime;

/**
 * 交易评价（B3）。订单完成后买卖双方各可评价对方一次。
 * role 记录评价人当时的身份，便于前端区分「买家评我」与「卖家评我」。
 */
public class Review {
    private Long id;

    private Long orderId;
    private Long goodsId;
    private Long reviewerId;
    private Long revieweeId;

    /** 评价人身份：buyer（买家评卖家）/ seller（卖家评买家） */
    private String role;

    /** 1-5 星 */
    private Integer score;

    private String content;
    private LocalDateTime createdAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getOrderId() {
        return orderId;
    }

    public void setOrderId(Long orderId) {
        this.orderId = orderId;
    }

    public Long getGoodsId() {
        return goodsId;
    }

    public void setGoodsId(Long goodsId) {
        this.goodsId = goodsId;
    }

    public Long getReviewerId() {
        return reviewerId;
    }

    public void setReviewerId(Long reviewerId) {
        this.reviewerId = reviewerId;
    }

    public Long getRevieweeId() {
        return revieweeId;
    }

    public void setRevieweeId(Long revieweeId) {
        this.revieweeId = revieweeId;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public Integer getScore() {
        return score;
    }

    public void setScore(Integer score) {
        this.score = score;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
