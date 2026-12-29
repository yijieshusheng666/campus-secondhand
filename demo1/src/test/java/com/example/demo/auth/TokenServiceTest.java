package com.example.demo.auth;

import static org.junit.jupiter.api.Assertions.*;
import java.time.*;
import org.junit.jupiter.api.Test;

class TokenServiceTest {
    private static final String SECRET="unit-test-only-key-7fd35b9e3d4bc727ee";
    private static final String OTHER="second-test-signing-secret-a14c9b81e4b";
    private static final String HASH="stored-password-hash";
    @Test void signedTokenContainsUniqueSessionAndCredentialVersion() {
        TokenService service=new TokenService(SECRET,3600);
        AuthUser a=service.verify(service.issue(42L,"admin",HASH));
        AuthUser b=service.verify(service.issue(42L,"admin",HASH));
        assertNotNull(a);assertNotNull(b);
        assertEquals(42L,a.id());assertTrue(a.isAdmin());
        assertNotEquals(a.jti(),b.jti());
        assertTrue(service.matchesCredential(HASH,a.credentialVersion()));
        assertFalse(service.matchesCredential("changed-hash",a.credentialVersion()));
    }
    @Test void defaultsToUserAndRejectsTamperedOrForeignSignatures() {
        TokenService service=new TokenService(SECRET,3600);
        String token=service.issue(9L,null,HASH);
        assertEquals("user",service.verify(token).role());
        String forged="eyJ1aWQiOjEsInJvbGUiOiJhZG1pbiIsImV4cCI6NDEwMjQ0NDgwMH0"+token.substring(token.indexOf('.'));
        assertNull(service.verify(forged));
        assertNull(service.verify(new TokenService(OTHER,3600).issue(1L,"admin",HASH)));
    }
    @Test void strictExpirationAndMalformedClaims() {
        Clock start=Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"),ZoneOffset.UTC);
        String token=new TokenService(SECRET,60,start).issue(1L,"user",HASH);
        TokenService verifier=new TokenService(SECRET,60,Clock.offset(start,Duration.ofSeconds(60)));
        assertNull(verifier.verify(token),"Token is invalid at expiration, not one second later");
        for(String bad:new String[]{"","a.",".b","!!!.???","a.b.c","xx".repeat(3000)})
            assertNull(verifier.verify(bad));
        assertNull(verifier.verify(null));
    }
    @Test void missingWeakSecretAndUnsafeTtlAreRejected() {
        assertThrows(IllegalStateException.class,()->new TokenService("",3600));
        assertThrows(IllegalStateException.class,()->new TokenService("weak",3600));
        assertThrows(IllegalStateException.class,()->new TokenService("x".repeat(40),3600));
        assertThrows(IllegalStateException.class,()->new TokenService(SECRET,0));
        assertThrows(IllegalStateException.class,()->new TokenService(SECRET,604800));
    }
    @Test void bcryptByteLimitAndKnownDefaultPasswords() {
        assertFalse(PasswordPolicy.isStrong("admin123"));
        assertFalse(PasswordPolicy.isStrong("admin12345678"));
        assertFalse(PasswordPolicy.isStrong("测试".repeat(20)+"123"));
        assertTrue(PasswordPolicy.isStrong("s0mething-strong-2026"));
    }
}
