package com.example.demo.controller;

import java.util.*;
import org.springframework.http.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import com.example.demo.auth.AuthContext;
import com.example.demo.entity.User;
import com.example.demo.mapper.UserMapper;
import com.example.demo.service.IdentityPrivacy;
import com.example.demo.web.PageBounds;

@RestController
@RequestMapping("/api/admin/users")
public class IdentityAdminController {
    private final UserMapper users;
    private final IdentityPrivacy privacy;
    public IdentityAdminController(UserMapper users,IdentityPrivacy privacy){this.users=users;this.privacy=privacy;}

    /** A full claimant record is disclosed per pending review, not in a bulk user list. */
    @GetMapping("/{id}/verification-detail")
    @Transactional
    public ResponseEntity<?> detail(@PathVariable Long id){
        Long actor=AuthContext.requireUserId();
        if(!activeAdmin(actor)||actor.equals(id))return denied();
        User user=users.findByIdForUpdate(id);
        if(user==null)return ResponseEntity.notFound().build();
        if(!"PENDING".equals(user.getVerificationStatus())||user.getRealName()==null)
            return ResponseEntity.status(409).body(Map.of("success",false,"message","当前没有待核验的身份申请"));
        privacy.protectLegacy(user);
        Map<String,Object> data=new LinkedHashMap<>();
        data.put("id",id);data.put("username",user.getUsername());data.put("stuid",user.getStuid());
        data.put("realName",privacy.readName(user));data.put("verificationStatus",user.getVerificationStatus());
        privacy.accessEvent(id,actor,"REVIEW_DETAIL");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("success",true,"data",data));
    }

    @GetMapping("/{id}/verification-history")
    @Transactional
    public ResponseEntity<?> history(@PathVariable Long id,@RequestParam(defaultValue="1")int page,
                                      @RequestParam(defaultValue="20")int size){
        Long actor=AuthContext.requireUserId();
        if(!activeAdmin(actor)||actor.equals(id))return denied();
        if(users.findById(id)==null)return ResponseEntity.notFound().build();
        PageBounds bounds=PageBounds.of(page,Math.min(size,50));
        var data=privacy.reviewHistory(id,bounds.size(),bounds.offset());
        privacy.accessEvent(id,actor,"HISTORY_READ");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("success",true,"data",data,
                "page",bounds.page(),"size",bounds.size(),"total",privacy.countReviews(id)));
    }
    private boolean activeAdmin(Long actor){return AuthContext.isAdmin()&&users.lockActiveAdminIds().contains(actor);}
    private static ResponseEntity<?> denied(){
        return ResponseEntity.status(403).body(Map.of("success",false,"message","需要有效管理员权限"));
    }
}
