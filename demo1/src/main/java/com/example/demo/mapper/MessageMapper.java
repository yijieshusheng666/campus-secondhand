package com.example.demo.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.example.demo.entity.Message;

@Mapper
public interface MessageMapper {

    /** 某件商品下两个用户之间的完整对话（双向），按时间正序 */
    List<Message> findConversation(@Param("goodsId") Long goodsId,
                                   @Param("a") Long a,
                                   @Param("b") Long b);

    /** 我参与过的全部消息（我发出的 + 我收到的），按时间倒序 */
    List<Message> findByUserId(@Param("userId") Long userId);

    int insert(Message message);
}
