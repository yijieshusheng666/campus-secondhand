package com.example.demo.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;

/**
 * HMAC-signed short-lived session cookie. Its random session identifier must also be
 * active in the database; a signature alone is not authentication.
 */
@Component
public class TokenService {
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private final byte[] secret;
    private final long ttlSeconds;
    private final Clock clock;

    @Autowired
    public TokenService(@Value("${app.auth.secret:}") String configuredSecret,
                        @Value("${app.auth.ttl-seconds:3600}") long ttlSeconds) {
        this(configuredSecret, ttlSeconds, Clock.systemUTC());
    }

    TokenService(String configuredSecret, long ttlSeconds, Clock clock) {
        if (configuredSecret == null || configuredSecret.isBlank()
                || configuredSecret.getBytes(StandardCharsets.UTF_8).length < 32
                || configuredSecret.codePoints().distinct().count() < 12) {
            throw new IllegalStateException("app.auth.secret must be configured with at least 32 bytes of random secret material");
        }
        if (ttlSeconds < 60 || ttlSeconds > 86400) {
            throw new IllegalStateException("app.auth.ttl-seconds must be between 60 and 86400");
        }
        secret = configuredSecret.getBytes(StandardCharsets.UTF_8);
        this.ttlSeconds = ttlSeconds;
        this.clock = clock;
    }

    public long ttlSeconds() { return ttlSeconds; }

    public String credentialVersion(String passwordHash) {
        return encode(sign("credential:" + passwordHash));
    }

    public boolean matchesCredential(String passwordHash, String version) {
        return passwordHash != null && version != null && MessageDigest.isEqual(
                credentialVersion(passwordHash).getBytes(StandardCharsets.US_ASCII),
                version.getBytes(StandardCharsets.US_ASCII));
    }

    public String issue(Long userId, String role, String passwordHash) {
        if (userId == null || userId <= 0 || passwordHash == null) throw new IllegalArgumentException("Invalid credentials");
        JSONObject payload = new JSONObject();
        payload.put("uid", userId);
        payload.put("cv", credentialVersion(passwordHash));
        payload.put("jti", UUID.randomUUID().toString());
        payload.put("role", "admin".equals(role) ? "admin" : "user");
        payload.put("exp", clock.instant().getEpochSecond() + ttlSeconds);
        String body = encode(payload.toJSONString().getBytes(StandardCharsets.UTF_8));
        return body + "." + encode(sign(body));
    }

    public AuthUser verify(String token) {
        if (token == null || token.isBlank() || token.length() > 4096) return null;
        int dot = token.indexOf('.');
        if (dot <= 0 || dot != token.lastIndexOf('.') || dot == token.length()-1) return null;
        String body = token.substring(0, dot);
        String signature = token.substring(dot+1);
        try {
            if (!MessageDigest.isEqual(Base64.getUrlDecoder().decode(signature), sign(body))) return null;
            JSONObject payload = JSON.parseObject(new String(Base64.getUrlDecoder().decode(body), StandardCharsets.UTF_8));
            Long uid = payload.getLong("uid");
            Long exp = payload.getLong("exp");
            String cv = payload.getString("cv");
            String jti = payload.getString("jti");
            long now = clock.instant().getEpochSecond();
            if (uid == null || uid <= 0 || exp == null || exp <= now || exp > now + 86400
                    || cv == null || cv.length() != 43 || jti == null
                    || !UUID.fromString(jti).toString().equals(jti)) return null;
            return new AuthUser(uid, "admin".equals(payload.getString("role")) ? "admin" : "user",
                    cv, jti, exp, false);
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private byte[] sign(String body) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret, HMAC_ALGORITHM));
            return mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("Session signature unavailable", e);
        }
    }

    private static String encode(byte[] raw) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }
}
