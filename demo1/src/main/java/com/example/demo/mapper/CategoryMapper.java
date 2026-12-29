package com.example.demo.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.example.demo.entity.Category;

@Mapper
public interface CategoryMapper {

    /** 全部分类（带各分类下的商品数 goodsCount） */
    List<Category> findAll();

    Category findById(@Param("id") Long id);

    Category findByName(@Param("name") String name);

    int countByName(@Param("name") String name);

    int countByNameExcludingId(@Param("name") String name, @Param("id") Long id);

    List<Long> lockAllIds();
    int countWantedByCategory(@Param("name")String name);
    int countGoodsByCategory(@Param("name") String name);

    int insert(Category category);

    int update(Category category);

    int deleteById(@Param("id") Long id);

    int updateGoodsCategory(@Param("oldName") String oldName, @Param("newName") String newName);

    int updateWantedCategory(@Param("oldName") String oldName, @Param("newName") String newName);

    long countAll();
}
