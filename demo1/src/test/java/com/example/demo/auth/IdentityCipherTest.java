package com.example.demo.auth;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import com.example.demo.service.IdentityCipher;

class IdentityCipherTest {
    private static final String KEY="AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
    private static final String OTHER="AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=";
    @Test void randomNonceRoundTripAndBoundAuthenticatedEncryption(){
        IdentityCipher cipher=new IdentityCipher("",KEY);
        String first=cipher.seal("user:1:name","测试者"),second=cipher.seal("user:1:name","测试者");
        assertTrue(first.startsWith(IdentityCipher.PREFIX));assertNotEquals(first,second);
        assertEquals("测试者",cipher.open("user:1:name",first));
        assertThrows(ResponseStatusException.class,()->cipher.open("user:2:name",first));
        assertThrows(ResponseStatusException.class,()->cipher.open("user:1:review-reference",first));
        assertThrows(ResponseStatusException.class,()->new IdentityCipher(OTHER,KEY).open("user:1:name",first));
    }
    @Test void missingWrongOrPlaintextKeyFailClosed(){
        assertThrows(ResponseStatusException.class,()->new IdentityCipher("","").seal("user:1:name","secret"));
        assertThrows(IllegalStateException.class,()->new IdentityCipher("bad",""));
        assertThrows(ResponseStatusException.class,()->new IdentityCipher("",KEY).open("user:1:name","legacy plain"));
        assertEquals("",com.example.demo.service.IdentityPrivacy.maskedStudentNumber(null));
        assertEquals("ab***12",com.example.demo.service.IdentityPrivacy.maskedStudentNumber("abcde12"));
    }
}
