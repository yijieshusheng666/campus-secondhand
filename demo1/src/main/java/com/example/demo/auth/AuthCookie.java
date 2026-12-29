package com.example.demo.auth;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@Component
public class AuthCookie {
    public static final String NAME="CAMPUS_SESSION";
    private final TokenService tokens;
    private final boolean secure;
    public AuthCookie(TokenService tokens,
                      @Value("${app.auth.cookie-secure:true}") boolean secure,
                      Environment env) {
        if (!secure && env.acceptsProfiles(Profiles.of("prod", "production")))
            throw new IllegalStateException("Production session cookies require Secure");
        this.secure=secure;
        this.tokens=tokens;
    }
    public void set(HttpServletRequest req, HttpServletResponse res, String token) {
        write(req,res,token,tokens.ttlSeconds());
    }
    public void clear(HttpServletRequest req, HttpServletResponse res) { write(req,res,"",0); }
    private void write(HttpServletRequest req, HttpServletResponse res, String value, long maxAge) {
        res.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(NAME,value)
                .httpOnly(true).secure(secure || req.isSecure()).sameSite("Strict").path("/")
                .maxAge(Duration.ofSeconds(maxAge)).build().toString());
        res.setHeader(HttpHeaders.CACHE_CONTROL,"no-store");
    }
    /** Reject duplicate cookies; only the server-issued HttpOnly session cookie is an auth credential. */
    public static String extract(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        String found=null;
        for (Cookie cookie : cookies) {
            if (NAME.equals(cookie.getName())) {
                if (found != null) return null;
                found=cookie.getValue();
            }
        }
        return found;
    }
}
