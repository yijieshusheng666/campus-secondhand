package com.example.demo.auth;

import java.io.IOException;
import java.time.Duration;
import java.util.Set;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.AsyncHandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import com.example.demo.entity.User;
import com.example.demo.mapper.UserMapper;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.*;

@Component
public class AuthInterceptor implements AsyncHandlerInterceptor {
    // Compare Spring's resolved handler pattern, not client spelling or broad wildcards.
    private static final Set<String> PUBLIC_GET=Set.of(
            "/api", "/api/goods", "/api/goods/{id}", "/api/categories", "/api/users/{id}",
            "/api/reviews/goods/{goodsId}", "/api/reviews/credit", "/api/wanted/open",
            "/api/ai/search", "/api/ai/price-suggest", "/api/ai/health", "/uploads/{filename:.+}");
    private static final Set<String> PUBLIC_POST=Set.of(
            "/api/login", "/api/register", "/api/recommend", "/api/ai/chat", "/api/ai/chat/stream",
            "/api/auth/logout");
    private static final Set<String> CHANGE_ONLY=Set.of(
            "/api/auth/change-password","/api/auth/me","/api/auth/logout","/api/login","/api/register");
    private static final Set<String> EXPENSIVE_AI=Set.of(
            "/api/ai/chat","/api/ai/chat/stream","/api/ai/vision","/api/ai/summarize","/api/ai/negotiate",
            "/api/ai/moderate","/api/ai/reindex","/api/ai/ops/kb/import","/api/ai/ops/kb/reindex");
    private final TokenService tokens;
    private final UserMapper users;
    private final AuthSessionService sessions;
    private final RequestRateLimiter rate;
    private final SecurityOrigins origins;
    public AuthInterceptor(TokenService tokens, UserMapper users, AuthSessionService sessions,
                           RequestRateLimiter rate, SecurityOrigins origins) {
        this.tokens=tokens; this.users=users; this.sessions=sessions; this.rate=rate; this.origins=origins;
    }

    @Override public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws IOException {
        AuthContext.clear();
        if (req.getDispatcherType()==DispatcherType.ERROR || "OPTIONS".equals(req.getMethod())) return true;
        String path = String.valueOf(req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
        String method=req.getMethod();
        boolean read="GET".equals(method)||"HEAD".equals(method);
        // All API mutations are protected against cross-site form submissions and login CSRF.
        if (!read && (!"1".equals(req.getHeader("X-CSRF-Guard")) || !origins.allowed(req)))
            return reject(res, HttpStatus.FORBIDDEN,"CSRF_REJECTED","请求来源未获授权");

        // Per-IP and per-account guards run before expensive password / model calls.
        boolean initial=req.getDispatcherType()==DispatcherType.REQUEST;
        String ip=req.getRemoteAddr(); // Only the configured trusted proxy may supply the parsed remote address.
        if (initial && path.equals("/api/login")) {
            int retry=rate.acquire("login-ip:"+ip,30,Duration.ofMinutes(10));
            if(retry>0)return limited(res,retry);
        }
        if(initial && path.equals("/api/register")) {
            int retry=rate.acquire("register-ip:"+ip,10,Duration.ofMinutes(10));
            if(retry>0)return limited(res,retry);
        }

        AuthUser principal=tokens.verify(AuthCookie.extract(req));
        if(principal!=null) {
            User db=users.findById(principal.id());
            if(db==null || !Boolean.TRUE.equals(db.getEnabled())
                || !tokens.matchesCredential(db.getPassword(),principal.credentialVersion())
                || !sessions.active(principal)) principal=null;
            else principal=new AuthUser(db.getId(),db.getRole(),principal.credentialVersion(),
                    principal.jti(),principal.expiresAtEpoch(),db.getMustChangePassword());
        }
        boolean publicPath=(read && PUBLIC_GET.contains(path)) || ("POST".equals(method) && PUBLIC_POST.contains(path));
        if(!publicPath && principal==null)
            return reject(res,HttpStatus.UNAUTHORIZED,"UNAUTHENTICATED","请先登录");
        if(principal!=null && principal.mustChangePassword() && !CHANGE_ONLY.contains(path))
            return reject(res,HttpStatus.FORBIDDEN,"PASSWORD_CHANGE_REQUIRED","必须先修改临时或弱密码");
        if(isAdminOnly(path) && (principal==null || !principal.isAdmin()))
            return reject(res,HttpStatus.FORBIDDEN,"FORBIDDEN","需要管理员权限");

        if(initial) {
            int retry=0;
            if(read && path.equals("/api/ai/health")) {
                // Health is cheap, cached and public; it must not drain the business
                // (search/price/ops) budget on a shared campus NAT. Keep a distinct
                // bounded global/IP admission guard instead of exempting it.
                Duration five=Duration.ofMinutes(5);
                retry=rate.acquireAll(new RequestRateLimiter.Limit("ai-health:global",1500,five),
                        new RequestRateLimiter.Limit("ai-health:ip:"+ip,120,five));
            } else if(path.startsWith("/api/ai/") || path.equals("/api/recommend")) {
                boolean expensive=EXPENSIVE_AI.contains(path);
                String bucket=expensive?"ai-expensive":"ai-light";
                // Global cap complements per-IP and per-user budgets when many accounts are used.
                Duration five=Duration.ofMinutes(5);
                RequestRateLimiter.Limit globalLimit=new RequestRateLimiter.Limit(bucket+":global",expensive?300:1500,five);
                RequestRateLimiter.Limit ipLimit=new RequestRateLimiter.Limit(bucket+":ip:"+ip,expensive?60:180,five);
                retry=principal==null?rate.acquireAll(globalLimit,ipLimit):rate.acquireAll(globalLimit,ipLimit,
                        new RequestRateLimiter.Limit(bucket+":user:"+principal.id(),expensive?20:120,five));
            } else if (path.equals("/api/messages") && "POST".equals(method) && principal!=null) {
                retry=rate.acquireAll(new RequestRateLimiter.Limit("message-ip:"+ip,120,Duration.ofMinutes(1)),
                        new RequestRateLimiter.Limit("message-user:"+principal.id(),20,Duration.ofMinutes(1)));
            } else if(path.equals("/api/auth/change-password") && principal!=null) {
                retry=rate.acquire("password-user:"+principal.id(),5,Duration.ofMinutes(10));
            } else if(path.equals("/api/user/verify") && principal!=null) {
                retry=rate.acquire("verify-user:"+principal.id(),5,Duration.ofMinutes(30));
            }
            if(retry>0)return limited(res,retry);
        }
        if(principal!=null)AuthContext.set(principal);
        if(path.startsWith("/api/")) res.setHeader(HttpHeaders.CACHE_CONTROL,"no-store");
        return true;
    }

    private boolean isAdminOnly(String path) {
        return path.startsWith("/api/admin/")||path.equals("/api/admin")
                ||path.startsWith("/api/ai/ops/")||path.equals("/api/ai/reindex")
                ||path.equals("/api/disputes/pending")||path.equals("/api/disputes/{id}/rule");
    }

    @Override public void afterCompletion(HttpServletRequest req,HttpServletResponse res,Object handler,Exception ex) {
        AuthContext.clear();
    }
    @Override public void afterConcurrentHandlingStarted(HttpServletRequest req,HttpServletResponse res,Object handler) {
        AuthContext.clear();
    }

    private static boolean limited(HttpServletResponse res,int retry) throws IOException {
        res.setHeader(HttpHeaders.RETRY_AFTER,String.valueOf(retry));
        return reject(res,HttpStatus.TOO_MANY_REQUESTS,"RATE_LIMITED","请求过于频繁，请稍后再试");
    }
    private static boolean reject(HttpServletResponse res,HttpStatus status,String code,String message) throws IOException {
        AuthContext.clear();
        res.setStatus(status.value()); res.setCharacterEncoding("UTF-8");
        res.setContentType(MediaType.APPLICATION_JSON_VALUE); res.setHeader(HttpHeaders.CACHE_CONTROL,"no-store");
        res.getWriter().write(com.alibaba.fastjson2.JSON.toJSONString(
                java.util.Map.of("success",false,"code",code,"message",message)));
        return false;
    }
}
