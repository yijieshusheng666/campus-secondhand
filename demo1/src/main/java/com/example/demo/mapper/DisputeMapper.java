package com.example.demo.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.example.demo.entity.Dispute;

@Mapper
public interface DisputeMapper {

    Dispute findById(@Param("id") Long id);

    /** 按状态查询：按提交时间倒序（最新提交优先处理） */
    List<Dispute> findByStatus(@Param("status") String status);

    /** 某人的全部纠纷（他发起的 + 他被指为对方的），按提交时间倒序 */
    List<Dispute> findByUserId(@Param("userId") Long userId);

    /** 同一订单不允许同时存在两条未处理纠纷（返回命中条数） */
    int countByOrderIdAndStatus(@Param("orderId") Long orderId,
                                @Param("status") String status);

    int insert(Dispute dispute);

    int update(Dispute dispute);

    default int save(Dispute dispute) {
        return dispute.getId() == null ? insert(dispute) : update(dispute);
    }
}
