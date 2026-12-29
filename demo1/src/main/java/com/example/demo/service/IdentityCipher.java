package com.example.demo.service;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Domain-separated identity encryption (never directly reuse the order AES key). */
@Component
public final class IdentityCipher {
    public static final String PREFIX="enc:id:v1:";
    private static final SecureRandom RANDOM=new SecureRandom();
    private final SecretKeySpec key;

    public IdentityCipher(@Value("${app.identity.data-key:}") String identityMaster,
                          @Value("${app.order.data-key:}") String orderMaster) {
        String master=identityMaster==null||identityMaster.isBlank()?orderMaster:identityMaster;
        if(master==null || master.isBlank()) { key=null; return; }
        try {
            byte[] root=Base64.getDecoder().decode(master.trim());
            if(root.length!=32)throw new IllegalArgumentException();
            Mac derive=Mac.getInstance("HmacSHA256");
            derive.init(new SecretKeySpec(root,"HmacSHA256"));
            byte[] derived=derive.doFinal("campus-secondhand/identity/aes-gcm/v1".getBytes(StandardCharsets.UTF_8));
            key=new SecretKeySpec(derived,"AES");
            Arrays.fill(root,(byte)0);Arrays.fill(derived,(byte)0);
        } catch(Exception bad) {
            throw new IllegalStateException("Identity encryption master key must be Base64-encoded 32 bytes");
        }
    }
    public boolean configured(){return key!=null;}
    private void requireKey(){
        if(key==null)throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"身份资料保护暂不可用");
    }
    public String seal(String binding,String plaintext){
        if(plaintext==null)return null;
        requireKey();
        try {
            byte[] nonce=new byte[12];RANDOM.nextBytes(nonce);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,key,new GCMParameterSpec(128,nonce));
            cipher.updateAAD(binding.getBytes(StandardCharsets.UTF_8));
            byte[] encrypted=cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] packed=Arrays.copyOf(nonce,nonce.length+encrypted.length);
            System.arraycopy(encrypted,0,packed,nonce.length,encrypted.length);
            return PREFIX+Base64.getEncoder().encodeToString(packed);
        } catch(Exception failure){
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"身份资料保护暂不可用");
        }
    }
    /** Reject malformed/plaintext records instead of exposing them as a fallback. */
    public String open(String binding,String protectedValue){
        if(protectedValue==null)return null;
        requireKey();
        try {
            if(!protectedValue.startsWith(PREFIX))throw new IllegalArgumentException();
            byte[] packed=Base64.getDecoder().decode(protectedValue.substring(PREFIX.length()));
            if(packed.length<28)throw new IllegalArgumentException();
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,Arrays.copyOf(packed,12)));
            cipher.updateAAD(binding.getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(Arrays.copyOfRange(packed,12,packed.length)),StandardCharsets.UTF_8);
        } catch(Exception failure){
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"身份资料保护暂不可用");
        }
    }
}
