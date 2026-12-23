package com.example.demo.entity;

import java.time.LocalDateTime;

/** 商品分类（后台「分类管理」维护，前台首页/发布页从接口读取）。 */
public class Category {
    private Long id;
    private String name;
    /** 首页分类胶囊的 emoji（没有专属图标时显示） */
    private String emoji;
    private Integer sortOrder;
    private LocalDateTime createdAt;

    /** 该分类下的商品数，仅列表查询时由 SQL 统计带出，不对应表字段 */
    private Long goodsCount;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getEmoji() {
        return emoji;
    }

    public void setEmoji(String emoji) {
        this.emoji = emoji;
    }

    public Integer getSortOrder() {
        return sortOrder;
    }

    public void setSortOrder(Integer sortOrder) {
        this.sortOrder = sortOrder;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public Long getGoodsCount() {
        return goodsCount;
    }

    public void setGoodsCount(Long goodsCount) {
        this.goodsCount = goodsCount;
    }
}
