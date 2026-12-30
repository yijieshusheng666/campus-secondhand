package com.example.demo.auth;

import static org.junit.jupiter.api.Assertions.*;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.math.BigDecimal;
import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import com.example.demo.entity.Goods;
import com.example.demo.entity.User;
import com.example.demo.mapper.GoodsMapper;
import com.example.demo.mapper.UserMapper;

/**
 * Uses only a separately provisioned loopback campus_auth_test database. No cleanup of
 * existing schemas, no external AI calls; unique synthetic test users make repeats safe.
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named="CAMPUS_AUTH_DB_URL",
        matches="jdbc:mysql://(127\\.0\\.0\\.1|localhost):[0-9]+/campus_auth_test([?].*)?")
class AuthDatabaseIntegrationTest {
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",()->System.getenv("CAMPUS_AUTH_DB_URL"));
        r.add("spring.datasource.username",()->System.getenv("CAMPUS_AUTH_DB_USER"));
        r.add("spring.datasource.password",()->System.getenv("CAMPUS_AUTH_DB_PASSWORD"));
        r.add("server.address",()->"127.0.0.1");
        r.add("management.server.port",()->"0");
        r.add("app.auth.secret",()->"disposable-auth-integration-secret-only-284961");
        r.add("app.auth.cookie-secure",()->"false");
        r.add("app.bootstrap.admin-stuid",()->"");r.add("app.bootstrap.admin-password",()->"");
        r.add("app.bootstrap.demo",()->"false");
        r.add("ai.service.url",()->"http://127.0.0.1:9");
        r.add("ai.ops.token",()->"test-only-internal-key-12345678901234");
        r.add("app.order.data-key",()->"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
    }
    @Autowired UserMapper users;
    @Autowired GoodsMapper goods;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder passwords;
    @Autowired ObjectMapper json;
    @Autowired com.example.demo.service.IdentityPrivacy privacy;
    @Autowired com.example.demo.service.IdentityCipher cipher;
    @Autowired com.example.demo.mapper.IdentityVerificationAuditMapper identityAudit;
    @Autowired com.example.demo.mapper.IdentityPrivacyEventMapper identityEvents;
    @Autowired org.springframework.transaction.support.TransactionTemplate transactions;
    @LocalServerPort int port;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
    private static final String PASSWORD="Integration-audit-83624";
    private static final String TEMP="Temporary-audit-197246";
    private static final String REPLACEMENT="Updated-secret-728164";

    private record Reply(int status,JsonNode json,String cookie,String cache) {}
    private Reply call(String method,String path,String cookie,String payload,boolean form) throws Exception {
        HttpRequest.Builder builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(15));
        if(cookie!=null)builder.header("Cookie",cookie);
        if(!"GET".equals(method))builder.header("X-CSRF-Guard","1");
        if(payload!=null)builder.header("Content-Type",form?"application/x-www-form-urlencoded":"application/json");
        builder.method(method,payload==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(payload,StandardCharsets.UTF_8));
        HttpResponse<String> response=http.send(builder.build(),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        JsonNode body=response.body().isBlank()?json.nullNode():json.readTree(response.body());
        return new Reply(response.statusCode(),body,response.headers().firstValue("Set-Cookie").orElse(""),response.headers().firstValue("Cache-Control").orElse(""));
    }
    private static String enc(String text){return URLEncoder.encode(text,StandardCharsets.UTF_8);}
    private static String sid(){return "audit"+UUID.randomUUID().toString().replace("-","").substring(0,10);}
    private static String cookie(Reply login){
        assertEquals(200,login.status());assertTrue(login.json().path("success").asBoolean());
        assertFalse(login.json().has("token"));assertTrue(login.cookie().contains("HttpOnly"));
        assertTrue(login.cookie().contains("SameSite=Strict"));
        return login.cookie().substring(0,login.cookie().indexOf(';'));
    }
    private Reply login(String sid,String pwd) throws Exception {
        return call("POST","/api/login",null,"stuid="+enc(sid)+"&password="+enc(pwd),true);
    }
    private Long register(String sid) throws Exception {
        Reply result=call("POST","/api/register",null,"username=TestUser&stuid="+enc(sid)+"&password="+enc(PASSWORD),true);
        assertEquals(200,result.status());assertTrue(result.json().path("success").asBoolean(),result.json().toString());
        return result.json().path("userId").longValue();
    }

    @Test void cookieSessionIdentityAdminAuditAndMessagePagingAgainstMigratedMySql() throws Exception {
        String buyerSid=sid(),sellerSid=sid(),adminSid=sid();
        Long buyerId=register(buyerSid),sellerId=register(sellerSid);
        User administrator=new User();administrator.setStuid(adminSid);administrator.setUsername("TestReviewer");
        administrator.setPassword(passwords.encode(PASSWORD));administrator.setRole("admin");administrator.setEnabled(true);
        administrator.setVerified(false);administrator.setCreatedAt(LocalDateTime.now());
        assertEquals(1,users.insert(administrator));

        String buyer=cookie(login(buyerSid,PASSWORD)),seller=cookie(login(sellerSid,PASSWORD));
        String admin=cookie(login(adminSid,PASSWORD));
        Reply me=call("GET","/api/auth/me",buyer,null,false);
        assertEquals(buyerId.longValue(),me.json().path("user").path("id").longValue());
        assertFalse(call("GET","/api/users/"+buyerId,null,null,false).json().has("stuid"));
        assertFalse(call("GET","/api/users/"+buyerId,seller,null,false).json().has("stuid"));

        for(String malformedName:List.of("··","·李","李··四")) {
            Reply invalidName=call("POST","/api/user/verify",buyer,json.writeValueAsString(Map.of("realName",malformedName)),false);
            assertEquals(400,invalidName.status());
            assertEquals("NONE",users.findById(buyerId).getVerificationStatus());
            assertNull(users.findById(buyerId).getRealName());
        }
        Reply pending=call("POST","/api/user/verify",buyer,"{\"realName\":\"李四\",\"verified\":true}",false);
        assertEquals(200,pending.status());
        assertEquals("PENDING",pending.json().path("verificationStatus").asText());
        assertFalse(pending.json().path("verified").asBoolean());
        assertFalse(users.findById(buyerId).getVerified());
        String storedName=jdbc.queryForObject("SELECT real_name FROM users WHERE id=?",String.class,buyerId);
        assertTrue(storedName.startsWith(com.example.demo.service.IdentityCipher.PREFIX));
        assertFalse(storedName.contains("李四"));
        assertEquals(1,jdbc.queryForObject("SELECT identity_data_version FROM users WHERE id=?",Integer.class,buyerId));
        Reply listUsers=call("GET","/api/admin/users?kw="+enc(buyerSid),admin,null,false);
        assertEquals(200,listUsers.status());
        JsonNode brief=listUsers.json().path("data").get(0);
        assertNotEquals(buyerSid,brief.path("stuid").asText());assertFalse(brief.has("realName"));
        String detailPath="/api/admin/users/"+buyerId+"/verification-detail";
        assertEquals(403,call("GET",detailPath,seller,null,false).status());
        assertFalse(call("GET","/api/users/"+buyerId,admin,null,false).json().has("stuid"));
        String decision="{\"approved\":true,\"evidenceReference\":\"TEST-SYNTHETIC-REGISTRAR-RECORD\"}";
        assertEquals(403,call("PUT","/api/admin/users/"+buyerId+"/verification",seller,decision,false).status());
        assertEquals(409,call("PUT","/api/admin/users/"+buyerId+"/verification",admin,decision,false).status(),
                "Direct approval without recorded claim review must fail");
        Reply detail=call("GET",detailPath,admin,null,false);
        assertEquals(200,detail.status(),detail.json().toString());
        assertEquals(buyerSid,detail.json().path("data").path("stuid").asText());
        assertEquals("李四",detail.json().path("data").path("realName").asText());
        assertTrue(detail.cache().contains("no-store"));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM identity_privacy_events WHERE user_id=? AND actor_id=? AND action='REVIEW_DETAIL'",
                Integer.class,buyerId,administrator.getId()));
        for(String invalidRef:List.of("https://example.invalid/fixture", "A".repeat(121), "00000000000", "０００００００００００","000-0000-0000")) {
            Reply invalid=call("PUT","/api/admin/users/"+buyerId+"/verification",admin,
                    json.writeValueAsString(Map.of("approved",true,"evidenceReference",invalidRef)),false);
            assertEquals(400,invalid.status(),invalid.json().toString());
            assertEquals("PENDING",users.findById(buyerId).getVerificationStatus());
            assertFalse(users.findById(buyerId).getVerified());
            assertNull(users.findById(buyerId).getVerificationEvidence());
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM identity_verification_audit WHERE user_id=?",Integer.class,buyerId));
        }
        Reply approved=call("PUT","/api/admin/users/"+buyerId+"/verification",admin,decision,false);
        assertEquals(200,approved.status(),approved.json().toString());
        assertTrue(approved.json().path("success").asBoolean());
        assertTrue(users.findById(buyerId).getVerified());
        assertNotNull(users.findById(buyerId).getVerificationReviewedAt());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM identity_verification_audit WHERE user_id=? AND reviewer_id=?",
                Integer.class,buyerId,administrator.getId()));
        assertEquals(400,call("PUT","/api/admin/users/"+buyerId+"/verification",admin,decision,false).status());
        String userRef=jdbc.queryForObject("SELECT verification_evidence FROM users WHERE id=?",String.class,buyerId);
        String auditRef=jdbc.queryForObject("SELECT evidence_reference FROM identity_verification_audit WHERE user_id=?",String.class,buyerId);
        assertTrue(userRef.startsWith(com.example.demo.service.IdentityCipher.PREFIX));
        assertTrue(auditRef.startsWith(com.example.demo.service.IdentityCipher.PREFIX));
        assertNotEquals(userRef,auditRef);
        assertFalse(userRef.contains("TEST-SYNTHETIC"));assertFalse(auditRef.contains("TEST-SYNTHETIC"));
        String historyPath="/api/admin/users/"+buyerId+"/verification-history";
        assertEquals(403,call("GET",historyPath,seller,null,false).status());
        Reply history=call("GET",historyPath,admin,null,false);
        assertTrue(history.cache().contains("no-store"));
        assertEquals(200,history.status(),history.json().toString());
        assertEquals("TEST-SYNTHETIC-REGISTRAR-RECORD",history.json().path("data").get(0).path("evidenceReference").asText());
        assertEquals("",call("GET","/api/users/"+buyerId,null,null,false).json().path("realNameMasked").asText());
        assertEquals("李*",call("GET","/api/users/"+buyerId,buyer,null,false).json().path("realNameMasked").asText());

        Goods product=new Goods();product.setTitle("Auth-test synthetic item");product.setCategory("图书教材");
        product.setPrice(new BigDecimal("1.00"));product.setDescription("Synthetic auth regression fixture");
        product.setUserId(sellerId);product.setStatus(Goods.STATUS_ON_SALE);product.setCreatedAt(LocalDateTime.now());
        assertEquals(1,goods.insert(product));

        String first=json.writeValueAsString(Map.of("goodsId",product.getId(),"toUserId",sellerId,"content","test inquiry"));
        String second=json.writeValueAsString(Map.of("goodsId",product.getId(),"toUserId",buyerId,"content","test response"));
        String bad=json.writeValueAsString(Map.of("goodsId",product.getId(),"toUserId",administrator.getId(),"content","invalid relation"));
        assertEquals(403,call("POST","/api/messages",buyer,bad,false).status());
        assertEquals(403,call("POST","/api/messages",seller,second,false).status());
        assertEquals(200,call("POST","/api/messages",buyer,first,false).status());
        assertEquals(200,call("POST","/api/messages",seller,second,false).status());
        Reply page=call("GET","/api/messages?goodsId="+product.getId()+"&peerId="+sellerId+"&size=1",buyer,null,false);
        assertEquals(200,page.status(),page.json().toString());
        assertEquals(1,page.json().size());assertEquals("test response",page.json().get(0).path("content").asText());
        long before=page.json().get(0).path("id").longValue();
        Reply earlier=call("GET","/api/messages?goodsId="+product.getId()+"&peerId="+sellerId+"&size=1&beforeId="+before,buyer,null,false);
        assertEquals("test inquiry",earlier.json().get(0).path("content").asText());
        Reply list=call("GET","/api/messages/conversations?page=1&size=1",buyer,null,false);
        assertEquals(200,list.status(),list.json().toString());assertEquals(1,list.json().size());
        assertEquals("test response",list.json().get(0).path("lastContent").asText(),list.json().toString());
        assertEquals(sellerId.longValue(),list.json().get(0).path("peerId").longValue());

        Reply withdrawn=call("POST","/api/user/verification/withdraw",buyer,null,false);
        assertEquals(200,withdrawn.status());
        assertEquals("NONE",withdrawn.json().path("verificationStatus").asText());
        User afterWithdrawal=users.findById(buyerId);
        assertFalse(afterWithdrawal.getVerified());
        assertNull(afterWithdrawal.getRealName());assertNull(afterWithdrawal.getVerificationEvidence());
        assertNotNull(afterWithdrawal.getIdentityRedactedAt());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM identity_verification_audit WHERE user_id=?",Integer.class,buyerId));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM identity_privacy_events WHERE user_id=? AND action='SELF_WITHDRAW'",Integer.class,buyerId));
        assertEquals(200,call("GET","/api/messages/conversations",buyer,null,false).status(),"withdrawal preserves account and trading conversation");
        assertEquals("TEST-SYNTHETIC-REGISTRAR-RECORD",call("GET",historyPath,admin,null,false).json().path("data").get(0).path("evidenceReference").asText());
        Reply reset=call("POST","/api/admin/users/"+buyerId+"/reset-password",admin,json.writeValueAsString(Map.of("password",TEMP)),false);
        assertEquals(200,reset.status(),reset.json().toString());
        assertFalse(reset.json().toString().contains(TEMP));assertTrue(users.findById(buyerId).getMustChangePassword());
        assertEquals(401,call("GET","/api/auth/me",buyer,null,false).status());
        Reply tempLogin=login(buyerSid,TEMP);
        assertTrue(tempLogin.json().path("mustChangePassword").asBoolean());
        String temporary=cookie(tempLogin);
        assertEquals(403,call("GET","/api/goods/mine",temporary,null,false).status());
        Reply changed=call("POST","/api/auth/change-password",temporary,
                json.writeValueAsString(Map.of("currentPassword",TEMP,"newPassword",REPLACEMENT)),false);
        assertEquals(200,changed.status(),changed.json().toString());
        assertEquals(401,call("GET","/api/auth/me",temporary,null,false).status());
        String fresh=cookie(login(buyerSid,REPLACEMENT));
        assertEquals(200,call("GET","/api/auth/me",fresh,null,false).status());
        Reply logout=call("POST","/api/auth/logout",fresh,null,false);
        assertEquals(200,logout.status());assertTrue(logout.cookie().contains("Max-Age=0"));
        assertEquals(401,call("GET","/api/auth/me",fresh,null,false).status());
    }

    @Test void legacyPlaintextBackfillAndExplicitRetentionKeepDecisionHistory() throws Exception {
        // Simulate legacy V6 plaintext rows after V7 has added version flags; the scope is this
        // separately named disposable DB. Default policy must never purge these old claims.
        String claimantSid=sid(),reviewerSid=sid(),approvedSid=sid(),disabledSid=sid();
        Long claimant=register(claimantSid),approvedUser=register(approvedSid),disabled=register(disabledSid);
        User reviewer=new User();reviewer.setStuid(reviewerSid);reviewer.setUsername("Legacy Reviewer");
        reviewer.setPassword(passwords.encode(PASSWORD));reviewer.setRole("admin");reviewer.setEnabled(true);reviewer.setCreatedAt(LocalDateTime.now());
        assertEquals(1,users.insert(reviewer));
        LocalDateTime old=LocalDateTime.now().minusDays(45);
        jdbc.update("UPDATE users SET real_name=?,verification_status='PENDING',verification_submitted_at=?,identity_data_version=0 WHERE id=?",
                "旧身份",old,claimant);
        jdbc.update("UPDATE users SET real_name=?,verified=TRUE,verification_status='APPROVED',verified_at=?,verification_reviewed_at=?,verification_reviewed_by=?,verification_evidence=?,identity_data_version=0 WHERE id=?",
                "已核验",old,old,reviewer.getId(),"LEGACY-APPROVED-REF",approvedUser);
        jdbc.update("UPDATE users SET real_name=?,verification_status='REJECTED',verification_reviewed_at=?,verification_evidence=?,identity_data_version=0,enabled=FALSE,disabled_at=? WHERE id=?",
                "停用人",old,"LEGACY-DISABLED-REF",old,disabled);
        jdbc.update("INSERT INTO identity_verification_audit(user_id,reviewer_id,approved,evidence_reference,reviewed_at,identity_data_version) VALUES(?,?,?,?,?,0)",
                approvedUser,reviewer.getId(),true,"LEGACY-APPROVED-REF",old);
        jdbc.update("INSERT INTO identity_verification_audit(user_id,reviewer_id,approved,evidence_reference,reviewed_at,identity_data_version) VALUES(?,?,?,?,?,0)",
                approvedUser,reviewer.getId(),true,"https://example.invalid/legacy-test",old);
        privacy.maintain(); // default retention disabled: only encryption.
        User migrated=users.findById(claimant);
        assertEquals("PENDING",migrated.getVerificationStatus());assertEquals(1,migrated.getIdentityDataVersion());
        assertTrue(migrated.getRealName().startsWith(com.example.demo.service.IdentityCipher.PREFIX));
        assertNotNull(users.findById(disabled).getRealName());
        assertTrue(users.findById(approvedUser).getVerified());
        String reviewerCookie=cookie(login(reviewerSid,PASSWORD));
        assertEquals("旧身份",call("GET","/api/admin/users/"+claimant+"/verification-detail",reviewerCookie,null,false)
                .json().path("data").path("realName").asText());
        Reply legacyHistory=call("GET","/api/admin/users/"+approvedUser+"/verification-history",reviewerCookie,null,false);
        assertEquals(200,legacyHistory.status());
        JsonNode legacyRows=legacyHistory.json().path("data");
        assertEquals(2,legacyRows.size());
        assertTrue(legacyRows.get(0).path("evidenceHidden").asBoolean());
        assertTrue(legacyRows.get(0).path("evidenceReference").isNull());
        assertFalse(legacyHistory.json().toString().contains("example.invalid"));
        assertEquals("LEGACY-APPROVED-REF",legacyRows.get(1).path("evidenceReference").asText());
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM identity_verification_audit WHERE user_id=? AND identity_data_version=1 AND evidence_reference IS NOT NULL",Integer.class,approvedUser));

        // Separately test explicit operator retention in the disposable test DB only.
        var policy=new com.example.demo.service.IdentityPrivacy(users,identityAudit,identityEvents,transactions,cipher,30,30,30,30);
        policy.maintain();
        assertNull(users.findById(claimant).getRealName());assertEquals("NONE",users.findById(claimant).getVerificationStatus());
        assertNull(users.findById(disabled).getRealName());
        User approvedRemaining=users.findById(approvedUser);
        assertTrue(approvedRemaining.getVerified());assertNotNull(approvedRemaining.getRealName());
        assertNull(approvedRemaining.getVerificationEvidence());
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM identity_verification_audit WHERE user_id=? AND approved=TRUE",Integer.class,approvedUser));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM identity_verification_audit WHERE user_id=? AND evidence_reference IS NULL AND evidence_redacted_at IS NOT NULL",Integer.class,approvedUser));
        assertTrue(login(claimantSid,PASSWORD).json().path("success").asBoolean(),"student login survives redaction");
    }
    @Test void categoryBoundariesRejectInvalidCreatesAndEditsWithoutDatabaseMutation() throws Exception {
        String adminSid=sid();
        User administrator=new User();administrator.setStuid(adminSid);administrator.setUsername("Category QA");
        administrator.setPassword(passwords.encode(PASSWORD));administrator.setRole("admin");administrator.setEnabled(true);
        administrator.setCreatedAt(LocalDateTime.now());assertEquals(1,users.insert(administrator));
        String admin=cookie(login(adminSid,PASSWORD));
        String categoryName=("cat"+UUID.randomUUID().toString().replace("-","")).substring(0,20);
        for(Map<String,Object> invalid:List.<Map<String,Object>>of(Map.of("name",categoryName,"emoji","x".repeat(21)),
                Map.of("name",categoryName,"sortOrder",-1),Map.of("name",categoryName,"sortOrder",1000),
                Map.of("name",categoryName,"sortOrder",1.5),Map.of("name",categoryName,"emoji",42))) {
            Reply rejected=call("POST","/api/admin/categories",admin,json.writeValueAsString(invalid),false);
            assertEquals(400,rejected.status());
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM categories WHERE name=?",Integer.class,categoryName));
        }
        String icon="📦".repeat(8);
        Reply created=call("POST","/api/admin/categories",admin,json.writeValueAsString(Map.of("name",categoryName,"emoji",icon,"sortOrder",999)),false);
        assertEquals(200,created.status(),created.json().toString());
        long id=created.json().path("categoryId").asLong();
        assertEquals(icon,jdbc.queryForObject("SELECT emoji FROM categories WHERE id=?",String.class,id));
        for(Map<String,Object> invalid:List.<Map<String,Object>>of(Map.of("name",categoryName,"emoji","x".repeat(21),"sortOrder",0),
                Map.of("name",categoryName,"emoji","📚","sortOrder",-1))) {
            Reply rejected=call("PUT","/api/admin/categories/"+id,admin,json.writeValueAsString(invalid),false);
            assertEquals(400,rejected.status());
            assertEquals(icon,jdbc.queryForObject("SELECT emoji FROM categories WHERE id=?",String.class,id));
            assertEquals(999,jdbc.queryForObject("SELECT sort_order FROM categories WHERE id=?",Integer.class,id));
        }
        Reply updated=call("PUT","/api/admin/categories/"+id,admin,json.writeValueAsString(Map.of("name",categoryName,"emoji","👨‍👩‍👧‍👦","sortOrder",0)),false);
        assertEquals(200,updated.status());
        assertEquals(0,jdbc.queryForObject("SELECT sort_order FROM categories WHERE id=?",Integer.class,id));
        assertEquals(200,call("DELETE","/api/admin/categories/"+id,admin,null,false).status());
    }

}
