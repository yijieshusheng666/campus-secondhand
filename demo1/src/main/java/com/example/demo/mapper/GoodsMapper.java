package com.example.demo.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.example.demo.entity.Goods;

@Mapper
public interface GoodsMapper {

    /** 前台可见商品：只在售，支持分类 + 关键词（标题/分类/描述/课程号）。 */
    default List<Goods> findAvailable(String category, String keyword) {
        return findAvailablePage(category, keyword, 100, 0);
    }

    List<Goods> findAvailablePage(@Param("category") String category, @Param("keyword") String keyword,
                                  @Param("limit") int limit, @Param("offset") long offset);
    /** Rank an authoritative public keyword match together with optional bounded AI candidate IDs.
     * Selection, filters and pagination are evaluated against one current DB read.
     * Empty aiIds is the exact same lexical path used by non-AI search. */
    List<Goods> findPublicSearchPage(@Param("category") String category, @Param("keyword") String keyword,
                                   @Param("maxPrice") Double maxPrice, @Param("aiIds") List<Long> aiIds,
                                   @Param("limit") int limit, @Param("offset") long offset);
    List<Goods> findRecentByUserId(@Param("userId") Long userId, @Param("limit") int limit);
    List<Goods> findMinePage(@Param("userId") Long userId, @Param("limit") int limit, @Param("offset") long offset);
    List<Goods> findPricingCandidates(@Param("category") String category, @Param("keyword") String keyword, @Param("limit") int limit);
    List<Goods> findByIds(@Param("ids") List<Long> ids);
    List<Goods> findByStatusPage(@Param("status") String status, @Param("limit") int limit, @Param("offset") long offset);

    /** 按 id 查询（不限制状态，详情、订单、消息、管理端都要用）。 */
    Goods findById(@Param("id") Long id);

    Long findSellerId(@Param("id") Long id);
    Long lockById(@Param("id") Long id);

    int changeStatus(@Param("id") Long id, @Param("expected") String expected, @Param("target") String target);

    @Deprecated default List<Goods> findAll(){return findAvailablePage(null,null,100,0); }

    @Deprecated default List<Goods> findByStatus(String status){return findByStatusPage(status,100,0); }

    @Deprecated default List<Goods> findByUserId(Long userId){return findMinePage(userId,100,0); }

    /** 管理端列表：可按关键词 / 分类 / 状态筛选，包含所有状态。 */
    default List<Goods> searchAdmin(String keyword, String category, String status) {
        return searchAdminPage(keyword, category, status, 100, 0);
    }
    List<Goods> searchAdminPage(@Param("keyword") String keyword, @Param("category") String category,
                                 @Param("status") String status, @Param("limit") int limit, @Param("offset") long offset);
    long countAdmin(@Param("keyword") String keyword, @Param("category") String category,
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
