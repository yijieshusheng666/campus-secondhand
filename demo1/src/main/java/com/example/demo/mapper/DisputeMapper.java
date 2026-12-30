package com.example.demo.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.example.demo.entity.Dispute;

@Mapper
public interface DisputeMapper {

    Dispute findById(@Param("id") Long id);
    Dispute findByIdForUpdate(@Param("id") Long id);
    List<Dispute> findStatusPage(@Param("status") String status,@Param("limit") int limit,@Param("offset") long offset);
    List<Dispute> findOrderPage(@Param("orderId") Long orderId,@Param("limit") int limit,@Param("offset") long offset);
    List<Dispute> findUserPage(@Param("userId") Long userId,@Param("limit") int limit,@Param("offset") long offset);
    int countAdverseRulings(@Param("userId") Long userId);
    int updateRuling(@Param("dispute") Dispute dispute,@Param("expected") String expected);

    /** 按状态查询：按提交时间倒序（最新提交优先处理） */
    @Deprecated default List<Dispute> findByStatus(String status){return findStatusPage(status,100,0); }

    /** 某人的全部纠纷（他发起的 + 他被指为对方的），按提交时间倒序 */
    @Deprecated default List<Dispute> findByUserId(Long userId){return findUserPage(userId,100,0); }

    /** 同一订单不允许同时存在两条未处理纠纷（返回命中条数） */
    int countByOrderIdAndStatus(@Param("orderId") Long orderId,
                                @Param("status") String status);

    int insert(Dispute dispute);

    int update(Dispute dispute);

    default int save(Dispute dispute) {
        return dispute.getId() == null ? insert(dispute) : update(dispute);
    }
}
