package com.example.demo.controller;

import java.time.LocalDateTime;
import java.util.Map;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import com.example.demo.auth.AuthContext;
import com.example.demo.entity.Goods;
import com.example.demo.entity.Message;
import com.example.demo.entity.User;
import com.example.demo.mapper.GoodsMapper;
import com.example.demo.mapper.MessageMapper;
import com.example.demo.mapper.UserMapper;
import com.example.demo.web.ApiResponses;
import com.example.demo.web.RequestUtils;

@RestController
@RequestMapping("/api/messages")
public class MessageController {
    private final MessageMapper messages;
    private final GoodsMapper goods;
    private final UserMapper users;
    public MessageController(MessageMapper messages,GoodsMapper goods,UserMapper users) {
        this.messages=messages;this.goods=goods;this.users=users;
    }

    @PostMapping
    public ResponseEntity<?> send(@RequestBody Map<String,Object> body) {
        Long goodsId=RequestUtils.longOf(body,"goodsId"), receiver=RequestUtils.longOf(body,"toUserId");
        Long sender=AuthContext.requireUserId();
        Object raw=body.get("content");
        if(!(raw instanceof String value)||value.isBlank()||value.length()>1000)
            return ResponseEntity.badRequest().body(ApiResponses.fail("消息长度需为1-1000个字符"));
        if(goodsId==null||receiver==null||sender.equals(receiver))
            return ResponseEntity.badRequest().body(ApiResponses.fail("消息对象不正确"));
        Goods item=goods.findById(goodsId);
        if(item==null)return ResponseEntity.notFound().build();
        if(!validPair(item,sender,receiver))return denied();
        User target=users.findById(receiver);
        if(target==null||!Boolean.TRUE.equals(target.getEnabled()))
            return ResponseEntity.badRequest().body(ApiResponses.fail("接收人不可用"));
        // A prospective buyer may initiate contact on a currently public listing, but a seller may
        // only initiate a reply to a known buyer/conversation or an actual order participant.
        if(!existingRelationship(item,sender,receiver))return denied();
        Message msg=new Message();
        msg.setGoodsId(goodsId);msg.setGoodsTitle(item.getTitle());msg.setFromUserId(sender);
        msg.setToUserId(receiver);msg.setContent(value.trim());msg.setCreatedAt(LocalDateTime.now());
        if(messages.insert(msg)!=1)throw new IllegalStateException("Message was not saved");
        return ResponseEntity.ok(ApiResponses.ok("已发送"));
    }
    @GetMapping
    public ResponseEntity<?> conversation(@RequestParam Long goodsId,@RequestParam Long peerId,
                @RequestParam(required=false) Long beforeId,
                @RequestParam(defaultValue="100") int size) {
        Long user=AuthContext.requireUserId();
        if(peerId.equals(user)||size<1||size>100||(beforeId!=null&&beforeId<=0))
            return ResponseEntity.badRequest().body(ApiResponses.fail("会话分页参数无效"));
        Goods item=goods.findById(goodsId);
        if(item==null)return ResponseEntity.notFound().build();
        if(!validPair(item,user,peerId)||!existingRelationship(item,user,peerId))return denied();
        return ResponseEntity.ok(messages.findConversationPage(goodsId,user,peerId,beforeId,size));
    }
    @GetMapping("/conversations")
    public ResponseEntity<?> conversations(@RequestParam(defaultValue="1") int page,
                                           @RequestParam(defaultValue="100") int size) {
        if(page<1||page>10000||size<1||size>100)
            return ResponseEntity.badRequest().body(ApiResponses.fail("会话列表分页参数无效"));
        return ResponseEntity.ok(messages.findConversations(AuthContext.requireUserId(),size,(long)(page-1)*size));
    }
    private static boolean validPair(Goods item,Long a,Long b) {
        return item.getUserId()!=null && !a.equals(b) && (a.equals(item.getUserId())||b.equals(item.getUserId()));
    }
    private boolean existingRelationship(Goods item,Long a,Long b) {
        Long seller=item.getUserId(),buyer=a.equals(seller)?b:a;
        if(a.equals(buyer)&&Goods.STATUS_ON_SALE.equals(item.getStatus()))return true;
        return messages.hasConversation(item.getId(),a,b)>0
                || messages.hasRelatedOrder(item.getId(),buyer,seller)>0;
    }
    private static ResponseEntity<?> denied() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponses.fail("没有可用的商品交易会话"));
    }
}
