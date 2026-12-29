package com.example.demo.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import java.util.List;

import com.example.demo.entity.GoodsImage;

@Mapper
public interface GoodsImageMapper {

    int insert(GoodsImage image);
    List<Long> findGoodsIdsByUrl(@Param("url")String url);
    List<String> findReferencedUrls(@Param("urls")List<String> urls);
    boolean existsByUrl(@Param("url")String url);
}
