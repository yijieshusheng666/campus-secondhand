package com.example.demo.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.example.demo.entity.Goods;

@Mapper
public interface GoodsMapper {

    /** 前台可见商品：只在售，支持分类 + 关键词（标题/分类/描述/课程号）。 */
    List<Goods> findAvailable(@Param("category") String category,
                              @Param("keyword") String keyword);

    /** 按 id 查询（不限制状态，详情、订单、消息、管理端都要用）。 */
    Goods findById(@Param("id") Long id);

    List<Goods> findAll();

    List<Goods> findByStatus(@Param("status") String status);

    List<Goods> findByUserId(@Param("userId") Long userId);

    /** 管理端列表：可按关键词 / 分类 / 状态筛选，包含所有状态。 */
    List<Goods> searchAdmin(@Param("keyword") String keyword,
                            @Param("category") String category,
                            @Param("status") String status);

    int insert(Goods goods);

    int update(Goods goods);

    default int save(Goods goods) {
        return goods.getId() == null ? insert(goods) : update(goods);
    }

    /** 分类改名时同步商品表里的分类名。 */
    int updateCategoryName(@Param("oldName") String oldName,
                           @Param("newName") String newName);

    long countAll();
}
