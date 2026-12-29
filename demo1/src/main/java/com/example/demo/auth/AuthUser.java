package com.example.demo.auth;

/** Verified token claims. Authorization always uses the current database role. */
public record AuthUser(Long id, String role, String credentialVersion,
                       String jti, long expiresAtEpoch, boolean mustChangePassword) {
    public AuthUser(Long id, String role) { this(id, role, null, null, 0, false); }
    public AuthUser(Long id, String role, String credentialVersion) {
        this(id, role, credentialVersion, null, 0, false);
    }
    public boolean isAdmin() { return "admin".equals(role); }
}
