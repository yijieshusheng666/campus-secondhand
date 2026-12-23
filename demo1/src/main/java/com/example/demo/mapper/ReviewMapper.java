package com.example.demo.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.example.demo.entity.Review;

@Mapper
public interface ReviewMapper {

    List<Review> findByRevieweeId(@Param("userId") Long userId);

    List<Review> findByReviewerId(@Param("userId") Long userId);

    List<Review> findByGoodsId(@Param("goodsId") Long goodsId);

    int countByRevieweeId(@Param("userId") Long userId);

    Double avgScoreByRevieweeId(@Param("userId") Long userId);

    /** 同一订单同一个人只能评价一次（返回命中条数，调用方 > 0 即已评价） */
    int countByOrderIdAndReviewerId(@Param("orderId") Long orderId,
                                    @Param("reviewerId") Long reviewerId);

    int insert(Review review);
}
