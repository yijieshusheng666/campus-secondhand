package com.example.demo.auth;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import com.example.demo.entity.User;
import com.example.demo.mapper.AuthSessionMapper;

@Service
public class AuthSessionService {
    private final TokenService tokens;
    private final AuthSessionMapper sessions;

    public AuthSessionService(TokenService tokens, AuthSessionMapper sessions) {
        this.tokens=tokens;
        this.sessions=sessions;
    }

    /** Called inside the user's locked login transaction. */
    public String issue(User user) {
        String token = tokens.issue(user.getId(), user.getRole(), user.getPassword());
        AuthUser claims = tokens.verify(token);
        if (claims == null || sessions.insert(claims.jti(), claims.id(),
                LocalDateTime.ofEpochSecond(claims.expiresAtEpoch(), 0, ZoneOffset.UTC)) != 1)
            throw new IllegalStateException("Unable to create authenticated session");
        return token;
    }

    public boolean active(AuthUser claims) {
        return claims.jti()!=null && sessions.isActive(claims.jti(), claims.id(), LocalDateTime.now(ZoneOffset.UTC)) == 1;
    }
    public void revoke(AuthUser claims) {
        if (claims != null && claims.jti() != null) sessions.delete(claims.jti(), claims.id());
    }
    public void revokeUser(Long userId) { sessions.deleteByUserId(userId); }

    @Scheduled(initialDelay=60000, fixedDelay=900000)
    public void purgeExpired() { sessions.deleteExpired(LocalDateTime.now(ZoneOffset.UTC)); }
}
