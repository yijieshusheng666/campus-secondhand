package com.example.demo.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.example.demo.entity.Order;

@Mapper
public interface OrderMapper {

    Order findById(@Param("id") Long id);

    Order findByIdForUpdate(@Param("id") Long id);

    List<Long> pendingIdsToReconcile(@Param("cutoff") java.time.LocalDateTime cutoff);

    @Deprecated default List<Order> findByBuyerId(Long buyerId){return findBuyerPage(buyerId,100,0); }

    @Deprecated default List<Order> findBySellerId(Long sellerId){return findSellerPage(sellerId,100,0); }

    @Deprecated default List<Order> findAll(){return searchAdminPage(null,null,100,0); }
    List<Order> findBuyerPage(@Param("buyerId") Long buyerId, @Param("limit") int limit, @Param("offset") long offset);
    List<Order> findSellerPage(@Param("sellerId") Long sellerId, @Param("limit") int limit, @Param("offset") long offset);
    default List<Order> findRecentByBuyerId(Long buyerId, int limit) { return findBuyerPage(buyerId, limit, 0); }
    default List<Order> findRecentBySellerId(Long sellerId, int limit) { return findSellerPage(sellerId, limit, 0); }
    List<Order> searchAdminPage(@Param("status") String status, @Param("kw") String kw, @Param("limit") int limit, @Param("offset") long offset);
    long countAdmin(@Param("status") String status, @Param("kw") String kw);
    int updateTransition(@Param("order") Order order, @Param("expected") String expected);
    List<Long> findLegacyPrivateIds();
    int updatePrivate(@Param("id") Long id, @Param("receiver") String receiver, @Param("phone") String phone, @Param("address") String address);
    int purgeTerminalPrivate(@Param("cutoff") java.time.LocalDateTime cutoff);
    boolean existsOrderImageForActor(@Param("url")String url,@Param("actorId")Long actorId);
    boolean existsOrderImage(@Param("url")String url);
    List<String> findReferencedOrderImageUrls(@Param("urls")List<String> urls);
    boolean existsParticipant(@Param("goodsId") Long goodsId,@Param("actorId") Long actorId);
    int countRecentPendingByBuyer(@Param("buyerId") Long buyerId);
    int countRecentBuyerSeller(@Param("buyerId") Long buyerId, @Param("sellerId") Long sellerId, @Param("cutoff") java.time.LocalDateTime cutoff);


    int insert(Order order);

    int update(Order order);

    default int save(Order order) {
        return order.getId() == null ? insert(order) : update(order);
    }
}
