package com.example.demo.service;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import org.slf4j.LoggerFactory;
import com.example.demo.entity.Order;
import com.example.demo.mapper.OrderMapper;

/** Shipping information is encrypted at rest, not put into AI prompts or admin list views. */
@Service
public class OrderPrivacy {
    private static final String PREFIX="enc:v1:";
    private static final SecureRandom RANDOM=new SecureRandom();
    private final OrderMapper orders;
    private final TransactionTemplate tx;
    private final SecretKeySpec key;
    private final int retentionDays;
    public OrderPrivacy(OrderMapper orders,TransactionTemplate tx,@Value("${app.order.data-key:}") String configured,
                        @Value("${app.order.retention-days:0}")int retentionDays) {
        if(retentionDays<0||retentionDays>36500)throw new IllegalArgumentException("Order privacy retention days must be 0..36500 (0 disables redaction)");
        this.orders=orders; this.tx=tx;this.retentionDays=retentionDays;
        if (configured==null||configured.isBlank()) {
            this.key=null;
            LoggerFactory.getLogger(getClass()).warn("Order data key missing: new orders disabled until APP_ORDER_DATA_KEY is configured");
        } else {
            byte[] decoded=Base64.getDecoder().decode(configured.trim());
            if(decoded.length!=32) throw new IllegalStateException("Order data key must be Base64-encoded 32 bytes");
            this.key=new SecretKeySpec(decoded,"AES");
        }
    }
    public boolean configured(){return key!=null;}
    private byte[] aad(Order o,String field) {
        return (field+":"+o.getGoodsId()+":"+o.getBuyerId()+":"+o.getSellerId()).getBytes(StandardCharsets.UTF_8);
    }
    private String encrypt(Order o,String field,String value) {
        if(value==null)return null;
        if (key==null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"订单隐私保护暂未配置");
        try {
            byte[] nonce=new byte[12]; RANDOM.nextBytes(nonce);
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE,key,new GCMParameterSpec(128,nonce));
            c.updateAAD(aad(o,field));
            byte[] encrypted=c.doFinal(value.getBytes(StandardCharsets.UTF_8));
            byte[] packed=new byte[nonce.length+encrypted.length];
            System.arraycopy(nonce,0,packed,0,nonce.length);
            System.arraycopy(encrypted,0,packed,nonce.length,encrypted.length);
            return PREFIX+Base64.getEncoder().encodeToString(packed);
        } catch(Exception e) { throw new IllegalStateException("Order field encryption failed",e); }
    }
    private String decrypt(Order o,String field,String value) {
        if(value==null || key==null || !value.startsWith(PREFIX)) return null;
        try {
            byte[] packed=Base64.getDecoder().decode(value.substring(PREFIX.length()));
            if(packed.length<28) return null;
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,java.util.Arrays.copyOf(packed,12)));
            c.updateAAD(aad(o,field));
            return new String(c.doFinal(java.util.Arrays.copyOfRange(packed,12,packed.length)),StandardCharsets.UTF_8);
        }catch(Exception e){
            LoggerFactory.getLogger(getClass()).warn("Order field decryption failed for order {}",o.getId());
            return null;
        }
    }
    public void protectNew(Order o) {
        if(!configured()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"订单隐私保护暂未配置");
        // For user input never accept a pre-encrypted marker.
        if (o.getReceiver().startsWith(PREFIX)||o.getPhone().startsWith(PREFIX)||o.getAddress().startsWith(PREFIX))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"收货信息格式无效");
        protect(o);
        o.setShippingDataVersion(1);
    }
    private void protect(Order o) {
        o.setReceiver(encrypt(o,"receiver",o.getReceiver()));
        o.setPhone(encrypt(o,"phone",o.getPhone()));
        o.setAddress(encrypt(o,"address",o.getAddress()));
    }
    /** Only buyer or seller during fulfilment sees decoded contact fields. */
    public void renderFor(Order o,Long actor) {
        boolean visible=actor!=null && (actor.equals(o.getBuyerId())
            ||(actor.equals(o.getSellerId())&&!OrderStateMachine.PENDING_PAY.equals(o.getStatus())&&!OrderLifecycle.terminal(o.getStatus())));
        if (visible && o.getShippingDataVersion()==1) {
            o.setReceiver(decrypt(o,"receiver",o.getReceiver()));
            o.setPhone(decrypt(o,"phone",o.getPhone()));
            o.setAddress(decrypt(o,"address",o.getAddress()));
        } else { o.setReceiver(null);o.setPhone(null);o.setAddress(null); }
    }

    /** Bounded legacy encryption; terminal contact redaction requires an explicit operator retention period. */
    @Scheduled(fixedDelay=60000,initialDelay=3000)
    public void maintain() {
        if (key==null) return;
        for(Long id:orders.findLegacyPrivateIds()) {
            tx.executeWithoutResult(s->{
                Order order=orders.findByIdForUpdate(id);
                if(order==null||order.getShippingDataVersion()!=0)return;
                protect(order);
                if(orders.updatePrivate(id,order.getReceiver(),order.getPhone(),order.getAddress())!=1)
                    throw new IllegalStateException("Order privacy migration raced");
            });
        }
        if(retentionDays>0)orders.purgeTerminalPrivate(LocalDateTime.now().minusDays(retentionDays));
    }
}
