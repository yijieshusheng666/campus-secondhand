package com.example.demo.controller;

import java.time.LocalDateTime;
import java.util.*;
import java.io.IOException;
import java.nio.file.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.*;
import org.springframework.core.io.FileSystemResource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import com.example.demo.auth.AuthContext;
import com.example.demo.entity.*;
import com.example.demo.mapper.*;
import com.example.demo.service.OrderStateMachine;
import com.example.demo.service.OrderLifecycle;
import com.example.demo.web.*;

/**
 * Dispute decisions, immutable scoped evidence and append-only appeal review.
 * Escrow is simulated; evidence or rulings cannot create a real transfer.
 */
@RestController
@RequestMapping("/api/disputes")
public class DisputeController {
    private static final int MAX_DETAIL=500;
    private static final int MAX_EVIDENCE=20;
    @Autowired private DisputeMapper disputeMapper;
    @Autowired private OrderMapper orderMapper;
    @Autowired private UserMapper userMapper;
    @Autowired private MessageMapper messageMapper;
    @Autowired private DisputeEvidenceMapper evidence;
    @Autowired private OrderLifecycle lifecycle;
    @Autowired private TransactionTemplate tx;

    @PostMapping
    @Transactional
    public ResponseEntity<?> create(@RequestBody Map<String,Object> body) {
        Long orderId=RequestUtils.longOf(body,"orderId");
        Long actor=AuthContext.requireUserId();
        if(orderId==null)return bad("缺少订单标识");
        Order order=orderMapper.findByIdForUpdate(orderId);
        if(order==null||!actor.equals(order.getBuyerId()))return ResponseEntity.notFound().build();
        if(!OrderStateMachine.canTransfer(order.getStatus(),OrderStateMachine.DISPUTED))return conflict("仅已发货或退款中的订单可以申请平台介入");
        if(disputeMapper.countByOrderIdAndStatus(orderId,Dispute.STATUS_PENDING)>0)return conflict("这笔订单已有待处理纠纷");
        String reason=RequestUtils.textOf(body,"reason"),detail=RequestUtils.textOf(body,"detail");
        if(reason.isBlank()||reason.length()>100||detail.length()>MAX_DETAIL)return bad("请填写1-100字原因，说明最多500字");
        LocalDateTime now=LocalDateTime.now();
        Dispute d=new Dispute();
        d.setOrderId(orderId);d.setGoodsId(order.getGoodsId());d.setGoodsTitle(order.getGoodsTitle());
        d.setInitiatorId(actor);d.setRespondentId(order.getSellerId());
        d.setReason(reason);d.setDetail(detail);d.setStatus(Dispute.STATUS_PENDING);d.setCreatedAt(now);
        if(disputeMapper.insert(d)!=1)throw new IllegalStateException("Dispute insert failed");
        append(d,actor,"description",reason+(detail.isBlank()?"":"："+detail),null,null,null,now);
        lifecycle.transitionLocked(order,OrderStateMachine.DISPUTED,actor,"提交交易纠纷");
        return ResponseEntity.ok(ApiResponses.ok("已提交平台介入，双方可在72小时内提交证据（模拟交易）",
            Map.of("disputeId",d.getId(),"orderStatus",order.getStatus(),"evidenceDeadline",deadline(d),"paymentMode","simulation")));
    }

    @GetMapping
    public ResponseEntity<?> list(@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="50")int size) {
        PageBounds b=PageBounds.of(page,size);
        return ResponseEntity.ok(ApiResponses.ok("ok",Map.of("data",view(disputeMapper.findUserPage(AuthContext.requireUserId(),b.size(),b.offset())),
            "page",b.page(),"size",b.size())));
    }

    /** Fetch only the dispute history attached to this order after proving visibility. */
    @GetMapping("/order/{orderId}")
    public ResponseEntity<?> byOrder(@PathVariable Long orderId,
        @RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="50")int size) {
        Order order=orderMapper.findById(orderId);
        Long actor=AuthContext.requireUserId();
        if(order==null||(!AuthContext.isAdmin()&&!actor.equals(order.getBuyerId())&&!actor.equals(order.getSellerId())))
            return ResponseEntity.notFound().build();
        PageBounds b=PageBounds.of(page,size);
        return ResponseEntity.ok(ApiResponses.ok("ok",Map.of("data",view(disputeMapper.findOrderPage(orderId,b.size(),b.offset())),
            "page",b.page(),"size",b.size())));
    }

    @GetMapping("/pending")
    public ResponseEntity<?> pending(@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="50")int size) {
        if(!AuthContext.isAdmin())return forbidden();
        PageBounds b=PageBounds.of(page,size);
        return ResponseEntity.ok(ApiResponses.ok("ok",Map.of("data",view(disputeMapper.findStatusPage(Dispute.STATUS_PENDING,b.size(),b.offset())),
            "handledList",view(disputeMapper.findStatusPage(Dispute.STATUS_HANDLED,b.size(),b.offset())),"page",b.page(),"size",b.size())));
    }

    @PostMapping("/{id}/evidence")
    @Transactional
    public ResponseEntity<?> submitEvidence(@PathVariable Long id,@RequestBody Map<String,Object> body) {
        Long actor=AuthContext.requireUserId();
        Dispute d=disputeMapper.findByIdForUpdate(id);
        if(!participant(d,actor))return ResponseEntity.notFound().build();
        LocalDateTime now=LocalDateTime.now();
        if(!accepting(d,now)||evidence.countEvidence(id,actor)>=MAX_EVIDENCE)return conflict("已超过证据提交期限或数量上限");
        String kind=RequestUtils.textOf(body,"kind"),content=RequestUtils.textOf(body,"content");
        Long messageId=null;
        if("message".equals(kind)){
            messageId=RequestUtils.longOf(body,"messageId");
            if(messageId==null)return bad("请选择有效会话消息");
            Message m=messageMapper.findEvidenceMessage(messageId,d.getGoodsId(),d.getInitiatorId(),d.getRespondentId());
            if(m==null)return ResponseEntity.notFound().build();
            // Store a server copy, not an attacker-supplied chat transcript.
            content="消息 #"+m.getId()+" · "+m.getCreatedAt()+" · 用户 "+m.getFromUserId()+"："+m.getContent();
        }else if(!Set.of("description","delivery").contains(kind))return bad("不支持的证据类型");
        if(content.isBlank()||content.length()>2000)return bad("证据说明需为1-2000字");
        append(d,actor,kind,content,messageId,null,null,now);
        return ResponseEntity.ok(ApiResponses.ok("证据已归档"));
    }

    @PostMapping("/{id}/evidence/image")
    public ResponseEntity<?> submitImage(@PathVariable Long id,@RequestParam("file") MultipartFile file,
            @RequestParam(defaultValue="") String content) {
        Long actor=AuthContext.requireUserId();
        Dispute first=disputeMapper.findById(id);
        if(!participant(first,actor))return ResponseEntity.notFound().build();
        if(!accepting(first,LocalDateTime.now())||content.length()>2000)return bad("证据已关闭或描述过长");
        Path root;
        SafeImages.Stored stored;
        try{root=PrivateEvidencePaths.ensure();stored=SafeImages.store(file,root);}
        catch(IllegalArgumentException e){return bad("图片必须为有效 JPEG/PNG/GIF 且不超过限制");}
        catch(IOException e){return ResponseEntity.status(503).body(ApiResponses.fail("证据存储暂不可用"));}
        boolean keep=false;
        try{
            ResponseEntity<?> result=tx.execute(status->{
                Dispute d=disputeMapper.findByIdForUpdate(id);
                if(!participant(d,actor))return ResponseEntity.notFound().build();
                if(!accepting(d,LocalDateTime.now())||evidence.countEvidence(id,actor)>=MAX_EVIDENCE)
                    return conflict("已超过证据提交期限或数量上限");
                append(d,actor,"image",content.trim(),null,stored.name(),stored.sha256(),LocalDateTime.now());
                return ResponseEntity.ok(ApiResponses.ok("图片证据已归档"));
            });
            keep=result!=null&&result.getStatusCode().is2xxSuccessful();
            return result;
        }finally{if(!keep)SafeImages.delete(root,stored.name());}
    }

    @GetMapping("/{id}/evidence/{evidenceId}/image")
    public ResponseEntity<?> evidenceImage(@PathVariable Long id,@PathVariable Long evidenceId)throws IOException {
        Dispute d=disputeMapper.findById(id);
        if(!visible(d,AuthContext.requireUserId()))return ResponseEntity.notFound().build();
        DisputeEvidence row=evidence.find(id,evidenceId);
        if(row==null||row.imageName()==null)return ResponseEntity.notFound().build();
        Path image;
        try{image=SafeImages.resolve(PrivateEvidencePaths.dir(),row.imageName());}
        catch(IllegalArgumentException e){return ResponseEntity.notFound().build();}
        if(!Files.isRegularFile(image,LinkOption.NOFOLLOW_LINKS)||!SafeImages.hash(image).equals(row.sha256()))
            return ResponseEntity.notFound().build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff")
            .contentType(MediaType.IMAGE_PNG).body(new FileSystemResource(image));
    }

    @PostMapping("/{id}/rule")
    @Transactional
    public ResponseEntity<?> rule(@PathVariable Long id,@RequestBody Map<String,Object> body) {
        Long actor=AuthContext.requireUserId();
        if(!AuthContext.isAdmin()||!userMapper.lockActiveAdminIds().contains(actor))return forbidden();
        Dispute first=disputeMapper.findById(id);
        if(first==null)return ResponseEntity.notFound().build();
        // Lock in consistent order (order, then dispute) across all adjudication operations.
        Order order=orderMapper.findByIdForUpdate(first.getOrderId());
        Dispute d=disputeMapper.findByIdForUpdate(id);
        if(d==null||order==null)return ResponseEntity.notFound().build();
        if(participant(d,actor))return forbidden();
        if(!Dispute.STATUS_PENDING.equals(d.getStatus())||!OrderStateMachine.DISPUTED.equals(order.getStatus()))
            return conflict("纠纷或订单状态已变化");
        if(!canRule(d,actor,LocalDateTime.now()))return conflict("请等待双方均提交证据或72小时举证期届满");
        String ruling=RequestUtils.textOf(body,"ruling"),note=RequestUtils.textOf(body,"note"),target;
        if(Dispute.RULING_BUYER.equals(ruling))target=OrderStateMachine.REFUNDED;
        else if(Dispute.RULING_SELLER.equals(ruling)){
            target=OrderLifecycle.disputeSellerRulingTarget(order);
            if(target==null)return conflict("历史订单未记录可靠的履约来源，无法自动恢复或模拟结算，请人工核实");
        }
        else return bad("请选择合法裁定结果");
        if(note.isBlank()||note.length()>500)return bad("必须记录1-500字裁决理由");
        LocalDateTime now=LocalDateTime.now();
        d.setStatus(Dispute.STATUS_HANDLED);d.setRuling(ruling);d.setRulingNote(note);d.setHandlerId(actor);d.setHandledAt(now);
        if(disputeMapper.updateRuling(d,Dispute.STATUS_PENDING)!=1)throw new IllegalStateException("Dispute CAS failed");
        append(d,actor,"ruling",ruling+"："+note,null,null,null,now);
        lifecycle.transitionLocked(order,target,actor,"管理员裁定模拟纠纷");
        return ResponseEntity.ok(ApiResponses.ok("模拟交易纠纷已裁定",Map.of("orderStatus",order.getStatus(),
            "escrowStatus",order.getEscrowStatus(),"paymentMode","simulation")));
    }

    @PostMapping("/{id}/appeal")
    @Transactional
    public ResponseEntity<?> appeal(@PathVariable Long id,@RequestBody Map<String,Object> body){
        Long actor=AuthContext.requireUserId();
        Dispute d=disputeMapper.findByIdForUpdate(id);
        if(!participant(d,actor))return ResponseEntity.notFound().build();
        if(!canAppeal(d,actor,LocalDateTime.now()))return conflict("仅败诉方可在裁定后14日内提交一次申诉");
        String content=RequestUtils.textOf(body,"content");
        if(content.isBlank()||content.length()>2000)return bad("申诉说明需为1-2000字");
        append(d,actor,"appeal",content,null,null,null,LocalDateTime.now());
        return ResponseEntity.ok(ApiResponses.ok("申诉已登记，等待人工复核，不会自动撤销裁决"));
    }

    @PostMapping("/{id}/appeal-response")
    @Transactional
    public ResponseEntity<?> respond(@PathVariable Long id,@RequestBody Map<String,Object> body){
        Long actor=AuthContext.requireUserId();
        if(!AuthContext.isAdmin()||!userMapper.lockActiveAdminIds().contains(actor))return forbidden();
        Dispute d=disputeMapper.findByIdForUpdate(id);
        if(d==null)return ResponseEntity.notFound().build();
        if(!canRespondAppeal(d,actor))return forbidden();
        String content=RequestUtils.textOf(body,"content");
        if(content.isBlank()||content.length()>2000)return bad("复核意见需为1-2000字");
        append(d,actor,"appeal_response",content,null,null,null,LocalDateTime.now());
        return ResponseEntity.ok(ApiResponses.ok("申诉复核意见已记录，原模拟资金状态不自动改变"));
    }

    private void append(Dispute d,Long actor,String kind,String content,Long messageId,String name,String digest,LocalDateTime now) {
        String sha=digest==null?SafeImages.hashText(kind+"\n"+content+"\n"+Objects.toString(messageId,"")):digest;
        if(evidence.append(d.getId(),actor,kind,content,messageId,name,sha,now)!=1)
            throw new IllegalStateException("Evidence append failed");
    }

    private List<Map<String,Object>> view(List<Dispute> disputes){
        List<Map<String,Object>> rows=new ArrayList<>();
        Long actor=AuthContext.requireUserId();
        for(Dispute d:disputes){
            if(!visible(d,actor))continue;
            List<DisputeEvidence> items=evidence.list(d.getId());
            List<Map<String,Object>> safe=new ArrayList<>();
            for(DisputeEvidence e:items) {
                Map<String,Object> row=new LinkedHashMap<>();
                row.put("id",e.id());row.put("authorId",e.authorId());row.put("kind",e.kind());row.put("content",e.content());
                row.put("messageId",e.messageId());row.put("sha256",e.sha256());row.put("submittedAt",e.submittedAt());
                row.put("imageUrl",e.imageName()==null?null:"/api/disputes/"+d.getId()+"/evidence/"+e.id()+"/image");
                safe.add(row);
            }
            Map<String,Object> m=new LinkedHashMap<>();
            m.put("id",d.getId());m.put("orderId",d.getOrderId());m.put("goodsId",d.getGoodsId());m.put("goodsTitle",d.getGoodsTitle());
            m.put("reason",d.getReason());m.put("detail",d.getDetail());m.put("status",d.getStatus());m.put("ruling",d.getRuling());
            m.put("rulingNote",d.getRulingNote());m.put("createdAt",d.getCreatedAt());m.put("handledAt",d.getHandledAt());
            m.put("initiatorId",d.getInitiatorId());m.put("respondentId",d.getRespondentId());
            m.put("initiatorName",nameOf(d.getInitiatorId(),"买家"));m.put("respondentName",nameOf(d.getRespondentId(),"卖家"));
            m.put("handlerName",nameOf(d.getHandlerId(),"平台"));
            LocalDateTime now=LocalDateTime.now();
            m.put("evidenceDeadline",deadline(d));m.put("appealDeadline",d.getHandledAt()==null?null:d.getHandledAt().plusDays(14));
            int buyerEvidence=evidence.countEvidence(d.getId(),d.getInitiatorId());
            int sellerEvidence=evidence.countEvidence(d.getId(),d.getRespondentId());
            int mine=actor.equals(d.getInitiatorId())?buyerEvidence:actor.equals(d.getRespondentId())?sellerEvidence:0;
            m.put("evidence",safe);m.put("paymentMode","simulation");
            m.put("serverNow",now);m.put("evidenceOpen",accepting(d,now));
            m.put("buyerEvidenceCount",buyerEvidence);m.put("sellerEvidenceCount",sellerEvidence);
            m.put("myEvidenceCount",mine);m.put("maxEvidencePerParticipant",MAX_EVIDENCE);
            Order disputed=Dispute.STATUS_PENDING.equals(d.getStatus())?orderMapper.findById(d.getOrderId()):null;
            m.put("sellerRulingOrderStatus",OrderLifecycle.disputeSellerRulingTarget(disputed));
            m.put("canRule",disputed!=null&&OrderStateMachine.DISPUTED.equals(disputed.getStatus())&&canRule(d,actor,now,buyerEvidence,sellerEvidence));
            m.put("canAddEvidence",participant(d,actor)&&accepting(d,now)&&mine<MAX_EVIDENCE);
            m.put("canAppeal",canAppeal(d,actor,now));m.put("canRespondAppeal",canRespondAppeal(d,actor));
            rows.add(m);
        }
        return rows;
    }
    private boolean participant(Dispute d,Long actor){return d!=null&&actor!=null&&(actor.equals(d.getInitiatorId())||actor.equals(d.getRespondentId()));}
    private boolean visible(Dispute d,Long actor){return d!=null&&(participant(d,actor)||AuthContext.isAdmin());}
    private LocalDateTime deadline(Dispute d){return d.getCreatedAt().plusHours(72);}
    private boolean accepting(Dispute d,LocalDateTime now){return Dispute.STATUS_PENDING.equals(d.getStatus())&&now.isBefore(deadline(d));}
    private boolean canRule(Dispute d,Long actor,LocalDateTime now){
        return canRule(d,actor,now,evidence.countEvidence(d.getId(),d.getInitiatorId()),evidence.countEvidence(d.getId(),d.getRespondentId()));
    }
    private boolean canRule(Dispute d,Long actor,LocalDateTime now,int buyerEvidence,int sellerEvidence){
        return AuthContext.isAdmin()&&!participant(d,actor)&&Dispute.STATUS_PENDING.equals(d.getStatus())&&
            (!now.isBefore(deadline(d))||(buyerEvidence>0&&sellerEvidence>0));
    }
    private boolean canAppeal(Dispute d,Long actor,LocalDateTime now){
        boolean loser=(Dispute.RULING_BUYER.equals(d.getRuling())&&actor.equals(d.getRespondentId()))||
            (Dispute.RULING_SELLER.equals(d.getRuling())&&actor.equals(d.getInitiatorId()));
        return loser&&Dispute.STATUS_HANDLED.equals(d.getStatus())&&d.getHandledAt()!=null&&now.isBefore(d.getHandledAt().plusDays(14))
            &&evidence.countKind(d.getId(),"appeal")==0;
    }
    private boolean canRespondAppeal(Dispute d,Long actor){
        return AuthContext.isAdmin()&&!participant(d,actor)&&Dispute.STATUS_HANDLED.equals(d.getStatus())
            &&evidence.countKind(d.getId(),"appeal")>0&&evidence.countKind(d.getId(),"appeal_response")==0;
    }
    private String nameOf(Long id,String fallback){User u=id==null?null:userMapper.findById(id);return u==null?fallback:u.getUsername();}
    private ResponseEntity<?> bad(String message){return ResponseEntity.badRequest().body(ApiResponses.fail(message));}
    private ResponseEntity<?> conflict(String message){return ResponseEntity.status(409).body(ApiResponses.fail(message));}
    private ResponseEntity<?> forbidden(){return ResponseEntity.status(403).body(ApiResponses.fail("没有操作权限"));}
}
