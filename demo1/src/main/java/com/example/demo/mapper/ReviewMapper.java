package com.example.demo.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.example.demo.entity.Review;

@Mapper
public interface ReviewMapper {

    @Deprecated default List<Review> findByRevieweeId(Long userId){return findReceivedPage(userId,100,0); }

    @Deprecated default List<Review> findByReviewerId(Long userId){return findSentPage(userId,100,0); }

    @Deprecated default List<Review> findByGoodsId(Long goodsId){return findGoodsPage(goodsId,100,0); }

    List<Review> findReceivedPage(@Param("userId") Long userId,@Param("limit") int limit,@Param("offset") long offset);
    List<Review> findSentPage(@Param("userId") Long userId,@Param("limit") int limit,@Param("offset") long offset);
    List<Review> findGoodsPage(@Param("goodsId") Long goodsId,@Param("limit") int limit,@Param("offset") long offset);
    java.util.Map<String,Object> goodsSummary(@Param("goodsId") Long goodsId);
    java.util.Map<String,Object> trustedSummary(@Param("userId") Long userId);
    int countByRevieweeId(@Param("userId") Long userId);

    Double avgScoreByRevieweeId(@Param("userId") Long userId);

    /** 同一订单同一个人只能评价一次（返回命中条数，调用方 > 0 即已评价） */
    int countByOrderIdAndReviewerId(@Param("orderId") Long orderId,
                                    @Param("reviewerId") Long reviewerId);

    int insert(Review review);
}
