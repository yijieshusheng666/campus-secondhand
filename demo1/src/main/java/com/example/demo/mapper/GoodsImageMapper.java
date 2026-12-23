package com.example.demo.mapper;

import org.apache.ibatis.annotations.Mapper;

import com.example.demo.entity.GoodsImage;

@Mapper
public interface GoodsImageMapper {

    int insert(GoodsImage image);
}
