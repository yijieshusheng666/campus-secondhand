package com.example.demo.controller;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.*;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import com.example.demo.auth.*;
import com.example.demo.entity.User;
import com.example.demo.mapper.UserMapper;

@RestController
@RequestMapping("/api")
public class AuthController {
    private static final String LOGIN_FAILED="学号或密码错误；如忘记密码或使用旧默认密码，请联系管理员";
    private final UserMapper users;
    private final PasswordEncoder passwords;
    private final AuthSessionService sessions;
    private final AuthCookie cookie;
    private final RequestRateLimiter rate;
    // One BCrypt calculation also for an unknown account to limit timing-based enumeration.
    private final String dummyHash;
    public AuthController(UserMapper users,PasswordEncoder passwords,AuthSessionService sessions,
                          AuthCookie cookie,RequestRateLimiter rate) {
        this.users=users; this.passwords=passwords; this.sessions=sessions; this.cookie=cookie; this.rate=rate;
        this.dummyHash=passwords.encode("not-a-real-account-948299");
    }
    private static String sid(String stuid) {
        return stuid==null?"":stuid.trim();
    }
    private static String accountKey(String sid) {
        // Case folding aligns with the case-insensitive DB unique key; do not expose IDs in logs.
        return "login-account:"+sid.toLowerCase(Locale.ROOT);
    }
    private static boolean validSid(String sid) { return sid.matches("[A-Za-z0-9]{4,20}"); }
    private static Map<String,Object> error(String msg) {
        return Map.of("success",false,"msg",msg,"message",msg);
    }
    private static ResponseEntity<Map<String,Object>> noStore(Map<String,Object> result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
    private static ResponseEntity<Map<String,Object>> fail(String message) {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(error(message));
    }
    private static Map<String,Object> view(User u) {
        Map<String,Object> m=new LinkedHashMap<>();
        m.put("id",u.getId());m.put("username",u.getUsername());m.put("stuid",u.getStuid());
        m.put("verified",Boolean.TRUE.equals(u.getVerified()));m.put("verifiedAt",u.getVerifiedAt());
        m.put("verificationStatus",u.getVerificationStatus());m.put("role",u.getRole());
        m.put("avatar",u.getAvatar());m.put("createdAt",u.getCreatedAt());
        m.put("mustChangePassword",u.getMustChangePassword());
        return m;
    }
    private static Map<String,Object> authenticated(User u) {
        return Map.of("success",true,"user",view(u),"mustChangePassword",u.getMustChangePassword());
    }

    @PostMapping(value="/login",consumes=MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    @Transactional
    public ResponseEntity<Map<String,Object>> login(@RequestParam String stuid,@RequestParam String password,
                                                    HttpServletRequest req,HttpServletResponse res) {
        // Never accept credentials in URL/query logs. Use the form-encoded request body.
        if(req.getQueryString()!=null)return fail("登录凭据必须由请求体提交");
        String sid=sid(stuid);
        if(!validSid(sid)||!PasswordPolicy.isValidInput(password)) return noStore(error(LOGIN_FAILED));
        String key=accountKey(sid);
        int retry=rate.acquire(key,5,Duration.ofMinutes(10));
        if(retry>0)return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER,String.valueOf(retry)).cacheControl(CacheControl.noStore())
                .body(error("登录尝试过多，请稍后重试"));
        User user=users.findByStuidForUpdate(sid);
        if(user==null) { passwords.matches(password,dummyHash); return noStore(error(LOGIN_FAILED)); }
        String stored=user.getPassword();
        boolean hashed=isBCrypt(stored);
        boolean match;
        if(hashed) match=passwords.matches(password,stored);
        else {
            passwords.matches(password,dummyHash);
            match=stored!=null && MessageDigest.isEqual(password.getBytes(StandardCharsets.UTF_8),stored.getBytes(StandardCharsets.UTF_8));
        }
        // A known legacy default credential cannot become a takeover path, even through change-password.
        if(!match || PasswordPolicy.isKnownUnsafe(password) || !Boolean.TRUE.equals(user.getEnabled()))
            return noStore(error(LOGIN_FAILED));
        boolean mustChange=user.getMustChangePassword() || !PasswordPolicy.isStrong(password) || !hashed;
        if(!hashed || mustChange!=user.getMustChangePassword()) {
            String hash=hashed?stored:passwords.encode(password);
            if(users.updatePassword(user.getId(),hash,mustChange)!=1)throw new IllegalStateException("Password update failed");
            user.setPassword(hash); user.setMustChangePassword(mustChange);
            if(!hashed)sessions.revokeUser(user.getId());
        }
        String token=sessions.issue(user);
        // Replacing the browser identity revokes the previous current session rather than leaving a stale token.
        sessions.revoke(AuthContext.userOrNull());
        cookie.set(req,res,token);
        rate.reset(key);
        return noStore(authenticated(user));
    }

    private static boolean isBCrypt(String hash) {
        return hash!=null && (hash.startsWith("$2a$") || hash.startsWith("$2b$") || hash.startsWith("$2y$"));
    }

    @PostMapping(value="/register",consumes=MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    @Transactional
    public ResponseEntity<Map<String,Object>> register(@RequestParam String username,@RequestParam String stuid,
                                                       @RequestParam String password,HttpServletRequest req) {
        if(req.getQueryString()!=null)return fail("注册凭据必须由请求体提交");
        String name=username==null?"":username.trim();
        String sid=sid(stuid);
        if(name.length()<2||name.length()>20)return noStore(error("昵称长度需为2-20个字符"));
        if(!validSid(sid))return noStore(error("学号格式不正确（4-20位字母或数字）"));
        if(!PasswordPolicy.isStrong(password))return noStore(error(PasswordPolicy.STRENGTH_MESSAGE));
        // A UNIQUE index is authoritative. Duplicate insertion can race; handle constraint violation.
        if(users.findByStuid(sid)!=null)return noStore(error("学号已被注册"));
        User u=new User();u.setUsername(name);u.setStuid(sid);u.setPassword(passwords.encode(password));
        u.setRole("user");u.setVerified(false);u.setEnabled(true);u.setCreatedAt(LocalDateTime.now());
        try { if(users.insert(u)!=1)throw new IllegalStateException("Registration failed"); }
        catch(DuplicateKeyException conflict) { return noStore(error("学号已被注册")); }
        return noStore(Map.of("success",true,"userId",u.getId()));
    }

    @GetMapping("/auth/me")
    public ResponseEntity<Map<String,Object>> me() {
        User user=users.findById(AuthContext.requireUserId());
        if(user==null || !Boolean.TRUE.equals(user.getEnabled()))return ResponseEntity.status(401).cacheControl(CacheControl.noStore()).body(error("请先登录"));
        return noStore(authenticated(user));
    }

    @PostMapping("/auth/logout")
    @Transactional
    public ResponseEntity<Map<String,Object>> logout(HttpServletRequest req,HttpServletResponse res) {
        sessions.revoke(AuthContext.userOrNull());
        cookie.clear(req,res);
        return noStore(Map.of("success",true));
    }

    @PostMapping("/auth/change-password")
    @Transactional
    public ResponseEntity<Map<String,Object>> changePassword(@RequestBody Map<String,Object> body,
                                                              HttpServletRequest req,HttpServletResponse res) {
        Object old=body.get("currentPassword"), next=body.get("newPassword");
        if(!(old instanceof String current)||!PasswordPolicy.isValidInput(current)
                ||!(next instanceof String replacement)||!PasswordPolicy.isStrong(replacement))
            return fail(PasswordPolicy.STRENGTH_MESSAGE);
        User user=users.findByIdForUpdate(AuthContext.requireUserId());
        if(user==null||!Boolean.TRUE.equals(user.getEnabled())||!isBCrypt(user.getPassword())
                ||!passwords.matches(current,user.getPassword()))return fail("当前密码错误");
        if(passwords.matches(replacement,user.getPassword()))return fail("新旧密码不能相同");
        if(users.updatePassword(user.getId(),passwords.encode(replacement),false)!=1)
            throw new IllegalStateException("Password update failed");
        sessions.revokeUser(user.getId());
        cookie.clear(req,res);
        return noStore(Map.of("success",true,"message","密码已修改，请重新登录"));
    }
}
