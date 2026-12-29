package com.example.demo.mapper;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import com.example.demo.entity.Message;

@Mapper
public interface MessageMapper {
    List<Message> findConversationPage(@Param("goodsId") Long goodsId,@Param("a") Long a,@Param("b") Long b,
                                       @Param("beforeId") Long beforeId,@Param("limit") int limit);
    int hasConversation(@Param("goodsId") Long goodsId,@Param("a") Long a,@Param("b") Long b);
    int hasRelatedOrder(@Param("goodsId") Long goodsId,@Param("buyerId") Long buyerId,@Param("sellerId") Long sellerId);
    List<Map<String,Object>> findConversations(@Param("userId") Long userId,@Param("limit") int limit,@Param("offset") long offset);
    Message findEvidenceMessage(@Param("id") Long id,@Param("goodsId") Long goodsId,@Param("a") Long a,@Param("b") Long b);
    int insert(Message message);
}
