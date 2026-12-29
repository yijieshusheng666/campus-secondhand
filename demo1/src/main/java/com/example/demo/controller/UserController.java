package com.example.demo.controller;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import com.example.demo.auth.AuthContext;
import com.example.demo.entity.User;
import com.example.demo.mapper.UserMapper;
import com.example.demo.service.CreditService;

@RestController
@RequestMapping("/api")
public class UserController {
    private static final Set<String> AVATARS=Set.of("avatar-1","avatar-2","avatar-3","avatar-4");
    private final UserMapper users;
    private final CreditService credit;
    public UserController(UserMapper users,CreditService credit) { this.users=users; this.credit=credit; }

    @GetMapping("/users/{id}")
    public ResponseEntity<Map<String,Object>> getById(@PathVariable Long id) {
        User user=users.findById(id);
        boolean privateView=id.equals(AuthContext.userIdOrNull()) || AuthContext.isAdmin();
        if(user==null || (!Boolean.TRUE.equals(user.getEnabled()) && !privateView))return ResponseEntity.notFound().build();
        Map<String,Object> body=new LinkedHashMap<>();
        body.put("id",user.getId());body.put("username",user.getUsername());body.put("avatar",user.getAvatar());
        body.put("verified",Boolean.TRUE.equals(user.getVerified()));
        body.put("realNameMasked",Boolean.TRUE.equals(user.getVerified())?maskName(user.getRealName()):"");
        body.putAll(credit.summaryOf(user.getId()));
        // Full student number and account role are strictly self/admin data; public views are whitelisted.
        if(privateView) {
            body.put("stuid",user.getStuid());
            body.put("role",user.getRole());
            body.put("verificationStatus",user.getVerificationStatus());
            body.put("verificationSubmittedAt",user.getVerificationSubmittedAt());
            body.put("mustChangePassword",user.getMustChangePassword());
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @PostMapping("/user/update")
    @Transactional
    public ResponseEntity<Map<String,Object>> update(@RequestBody Map<String,Object> body) {
        Long id=AuthContext.requireUserId();
        Object name=body.get("username"), avatarValue=body.get("avatar");
        if(name!=null && !(name instanceof String))return fail("昵称格式无效");
        if(avatarValue!=null && !(avatarValue instanceof String))return fail("头像格式无效");
        String username=name==null?null:name.toString().trim();
        String avatar=avatarValue==null?null:avatarValue.toString();
        if(username==null && avatar==null)return fail("没有要修改的内容");
        if(username!=null && (username.length()<2 || username.length()>20))return fail("昵称长度需为2-20个字符");
        if(avatar!=null && !AVATARS.contains(avatar))return fail("不支持的头像");
        User user=users.findByIdForUpdate(id);
        if(user==null || !Boolean.TRUE.equals(user.getEnabled()))return fail("用户不存在或不可用");
        users.updateProfile(id, username==null?user.getUsername():username, avatar==null?user.getAvatar():avatar);
        return ResponseEntity.ok(Map.of("success",true,"message","资料已更新"));
    }

    /** Submission is only a claim. Trusted school-record verification is a separate administrator decision. */
    @PostMapping("/user/verify")
    @Transactional
    public ResponseEntity<Map<String,Object>> verify(@RequestBody Map<String,Object> body) {
        Long id=AuthContext.requireUserId();
        User user=users.findByIdForUpdate(id);
        if(user==null || !Boolean.TRUE.equals(user.getEnabled()))return fail("用户不存在或不可用");
        if(Boolean.TRUE.equals(user.getVerified()))return ResponseEntity.ok(status(user,"该账号已经人工核验"));
        if("PENDING".equals(user.getVerificationStatus()))
            return ResponseEntity.ok(status(user,"身份信息已提交，等待管理员核验"));
        String stuid=user.getStuid()==null?"":user.getStuid();
        if(!stuid.matches("[A-Za-z0-9]{4,20}"))return fail("学号格式不正确");
        Object raw=body.get("realName");
        if(!(raw instanceof String))return fail("请填写真实姓名");
        String realName=raw.toString().trim();
        if(!realName.matches("^[\\p{IsHan}·]{2,10}$"))return fail("请填写2-10位中文真实姓名");
        LocalDateTime now=LocalDateTime.now();
        if(users.submitVerification(id,realName,now)!=1)
            return ResponseEntity.status(409).body(Map.of("success",false,"message","认证状态已变更，请刷新后重试"));
        user.setRealName(realName);user.setVerified(false);user.setVerifiedAt(null);
        user.setVerificationStatus("PENDING");user.setVerificationSubmittedAt(now);
        return ResponseEntity.ok(status(user,"已提交身份信息，待管理员核验；尚未实名认证"));
    }

    private static ResponseEntity<Map<String,Object>> fail(String message) {
        return ResponseEntity.badRequest().body(Map.of("success",false,"message",message));
    }
    private static Map<String,Object> status(User user,String message) {
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("success",true);result.put("message",message);result.put("verified",Boolean.TRUE.equals(user.getVerified()));
        result.put("verificationStatus",user.getVerificationStatus());
        result.put("verificationSubmittedAt",user.getVerificationSubmittedAt());
        result.put("realNameMasked",Boolean.TRUE.equals(user.getVerified())?maskName(user.getRealName()):"");
        return result;
    }
    private static String maskName(String name) {
        if(name==null||name.isBlank())return "";
        int count=name.codePointCount(0,name.length());
        if(count==1)return "*";
        int first=name.offsetByCodePoints(0,1);
        return name.substring(0,first)+"*".repeat(count-1);
    }
}
