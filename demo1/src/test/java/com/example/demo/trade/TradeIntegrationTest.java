package com.example.demo.trade;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.mock.web.MockMultipartFile;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.demo.auth.AuthCookie;
import com.example.demo.entity.*;
import com.example.demo.mapper.*;
import com.example.demo.service.*;
import com.example.demo.web.UploadPaths;

/** Only opt in to the dedicated disposable MySQL schema; never use developer/production DB. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledIfEnvironmentVariable(named="CAMPUS_TRADE_DB_URL",matches="jdbc:mysql://(?:127\\.0\\.0\\.1|localhost):[0-9]+/campus_trade_test(?:\\?.*)?")
class TradeIntegrationTest {
    static final String PASS="Trade-test-Password9482";
    static final String BASE64KEY=Base64.getEncoder().encodeToString(new byte[32]); // isolated test only
    static final Path MEDIA;
    private static final String OLD_UPLOAD=System.getProperty("app.upload.dir"), OLD_EVIDENCE=System.getProperty("app.private-evidence.dir");
    static {
        try{MEDIA=Files.createTempDirectory("campus-trade-test-");}
        catch(java.io.IOException e){throw new ExceptionInInitializerError(e);}
        System.setProperty("app.upload.dir",MEDIA.resolve("uploads").toString());
        System.setProperty("app.private-evidence.dir",MEDIA.resolve("private-evidence").toString());
    }
    @AfterAll
    static void restorePaths(){
        if(OLD_UPLOAD==null)System.clearProperty("app.upload.dir");else System.setProperty("app.upload.dir",OLD_UPLOAD);
        if(OLD_EVIDENCE==null)System.clearProperty("app.private-evidence.dir");else System.setProperty("app.private-evidence.dir",OLD_EVIDENCE);
    }
    @DynamicPropertySource
    static void config(DynamicPropertyRegistry props){
        String url=System.getenv("CAMPUS_TRADE_DB_URL");
        if(url==null||!url.matches("jdbc:mysql://(?:127\\.0\\.0\\.1|localhost):[0-9]+/campus_trade_test(?:\\?.*)?"))
            throw new IllegalStateException("Disposable trade DB required");
        props.add("spring.datasource.url",()->url);
        props.add("spring.datasource.username",()->System.getenv().getOrDefault("CAMPUS_TRADE_DB_USER",System.getenv("CAMPUS_TEST_DB_USER")));
        props.add("spring.datasource.password",()->System.getenv().getOrDefault("CAMPUS_TRADE_DB_PASSWORD",System.getenv("CAMPUS_TEST_DB_PASSWORD")));
        props.add("spring.flyway.enabled",()->true);
        props.add("spring.sql.init.mode",()->"never");
        props.add("app.order.data-key",()->BASE64KEY);
        props.add("app.order.retention-days",()->"180"); // synthetic disposable test policy only
        props.add("app.auth.secret",()->"trade-test-secret-not-production-987654321");
        props.add("app.auth.cookie-secure",()->false);
        props.add("app.bootstrap.demo",()->false);
        props.add("app.bootstrap.admin-stuid",()->"");
        props.add("app.bootstrap.admin-password",()->"");
    }

    @Autowired MockMvc mvc; @Autowired ObjectMapper json; @Autowired JdbcTemplate db;
    @Autowired UserMapper users; @Autowired GoodsMapper goods; @Autowired CategoryMapper categories;
    @Autowired OrderMapper orders; @Autowired PasswordEncoder passwords;
    @Autowired OrderExpiry expiry;
    @Autowired OrderPrivacy privacy;
    @Autowired CreditService credit;
    @Autowired com.example.demo.auth.AuthSessionService authSessions;
    @Autowired javax.sql.DataSource dataSource;
    @MockitoBean AiClient ai;

    @BeforeEach void mockIndex(){when(ai.indexMutationLock()).thenReturn(this);}
    record Account(Long id,String sid,Cookie session){}
    Account user(String role) throws Exception {
        String sid="T"+UUID.randomUUID().toString().replace("-","").substring(0,17);
        User u=new User();u.setUsername("测试"+sid.substring(0,8));u.setStuid(sid);u.setPassword(passwords.encode(PASS));
        u.setRole(role);u.setEnabled(true);u.setVerified(false);u.setCreatedAt(LocalDateTime.now());users.insert(u);
        MvcResult r=mvc.perform(post("/api/login").header("X-CSRF-Guard","1").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("stuid",sid).param("password",PASS)).andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true)).andReturn();
        String cookie=r.getResponse().getHeader("Set-Cookie");
        assertNotNull(cookie);
        String value=cookie.split(";",2)[0].substring((AuthCookie.NAME+"=").length());
        return new Account(u.getId(),sid,new Cookie(AuthCookie.NAME,value));
    }
    // Real authenticated session fixture, without consuming global login attempt budgets
    // in these high-concurrency DB tests. Chromium covers the actual login flow separately.
    Account sessionFixture(String role) {
        String sid="P"+UUID.randomUUID().toString().replace("-","").substring(0,17);
        User u=new User();u.setUsername("P1测试"+sid.substring(0,8));u.setStuid(sid);
        u.setPassword(passwords.encode(PASS));u.setRole(role);u.setEnabled(true);
        u.setVerified(false);u.setCreatedAt(LocalDateTime.now());assertEquals(1,users.insert(u));
        return new Account(u.getId(),sid,new Cookie(AuthCookie.NAME,authSessions.issue(u)));
    }
    Long goods(Account seller,String status){
        Goods g=new Goods();g.setTitle("测试商品 "+UUID.randomUUID());g.setCategory(categories.findAll().get(0).getName());
        g.setPrice(new java.math.BigDecimal("32.50"));g.setDescription("商品说明");g.setUserId(seller.id());g.setStatus(status);g.setCreatedAt(LocalDateTime.now());goods.insert(g);return g.getId();
    }
    MockHttpServletRequestBuilder body(MockHttpServletRequestBuilder req,Account a,Map<String,Object> body)throws Exception{
        return req.cookie(a.session()).header("X-CSRF-Guard","1").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body));
    }
    Map<String,Object> orderBody(Long goodsId){return Map.of("goodsId",goodsId,"receiver","测试收件人","phone","12345678901","address","测试校区一号");}
    long id(MvcResult r,String field)throws Exception{return json.readTree(r.getResponse().getContentAsByteArray()).get(field).asLong();}
    long order(Account buyer,Long g)throws Exception{return id(mvc.perform(body(post("/api/orders"),buyer,orderBody(g))).andExpect(status().isOk()).andExpect(jsonPath("$.paymentMode").value("simulation")).andReturn(),"orderId");}
    void transition(Account actor,long order,String status)throws Exception{
        mvc.perform(body(put("/api/orders/"+order+"/status"),actor,Map.of("status",status))).andExpect(status().isOk());
    }
    byte[] png()throws Exception{
        BufferedImage im=new BufferedImage(4,4,BufferedImage.TYPE_INT_RGB);ByteArrayOutputStream out=new ByteArrayOutputStream();
        ImageIO.write(im,"png",out);return out.toByteArray();
    }
    MockMultipartFile picture(String key)throws Exception{return new MockMultipartFile(key,"test.png","image/png",png());}

    @Test void concurrentCreateExpiryPrivacyAndReview() throws Exception {
        Account seller=user("user"),a=user("user"),b=user("user"),stranger=user("user");
        Long g=goods(seller,Goods.STATUS_ON_SALE);
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try{
            CountDownLatch go=new CountDownLatch(1);
            List<Future<MvcResult>> futures=new ArrayList<>();
            for(Account buyer:List.of(a,b))futures.add(pool.submit(()->{go.await();return mvc.perform(body(post("/api/orders"),buyer,orderBody(g))).andReturn();}));
            go.countDown();List<MvcResult> responses=List.of(futures.get(0).get(20,TimeUnit.SECONDS),futures.get(1).get(20,TimeUnit.SECONDS));
            assertEquals(1,responses.stream().filter(r->r.getResponse().getStatus()==200).count(),"only one buyer reserves");
            assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM orders WHERE goods_id=?",Integer.class,g));
            int winner=responses.get(0).getResponse().getStatus()==200?0:1;
            Account buyer=winner==0?a:b;
            long order=id(responses.get(winner),"orderId");
            assertEquals(Goods.STATUS_RESERVED,goods.findById(g).getStatus());
            assertTrue(db.queryForObject("SELECT receiver FROM orders WHERE id=?",String.class,order).startsWith("enc:v1:"));
            mvc.perform(get("/api/orders").param("role","seller").cookie(seller.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].receiver").doesNotExist());
            mvc.perform(get("/api/orders/"+order+"/events").cookie(stranger.session())).andExpect(status().isNotFound());

            // Expired order is released by the actual scheduler service, never payable after expiry.
            db.update("UPDATE orders SET created_at=? WHERE id=?",LocalDateTime.now().minusMinutes(31),order);
            mvc.perform(body(put("/api/orders/"+order+"/status"),buyer,Map.of("status",OrderStateMachine.PAID))).andExpect(status().isConflict());
            expiry.expire();
            assertEquals(OrderStateMachine.CANCELLED,orders.findById(order).getStatus());
            assertEquals(Goods.STATUS_ON_SALE,goods.findById(g).getStatus());

            long second=order(buyer,g);
            transition(buyer,second,OrderStateMachine.PAID);
            mvc.perform(get("/api/orders").param("role","seller").cookie(seller.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].receiver").value("测试收件人"));
            transition(seller,second,OrderStateMachine.SHIPPED);
            transition(buyer,second,OrderStateMachine.FINISHED);

            CountDownLatch reviewGo=new CountDownLatch(1);
            List<Future<Integer>> reviews=new ArrayList<>();
            for(int i=0;i<2;i++)reviews.add(pool.submit(()->{reviewGo.await();return mvc.perform(body(post("/api/reviews"),buyer,Map.of("orderId",second,"score",5,"content","测试评价"))).andReturn().getResponse().getStatus();}));
            reviewGo.countDown();
            assertEquals(1,List.of(reviews.get(0).get(20,TimeUnit.SECONDS),reviews.get(1).get(20,TimeUnit.SECONDS)).stream().filter(x->x==200).count());
            assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM reviews WHERE order_id=?",Integer.class,second));
            assertEquals(4,db.queryForObject("SELECT COUNT(*) FROM order_state_events WHERE order_id=?",Integer.class,second));
        } finally {pool.shutdownNow();}
    }

    @Test void moderationOfflineAndImageAuthorization() throws Exception {
        Account seller=user("user"),admin=user("admin"),other=user("user");
        String cat=categories.findAll().get(0).getName();
        when(ai.moderate(anyString(),anyString())).thenReturn(null);
        mvc.perform(multipart("/api/goods").file(picture("images")).param("title","出售电子烟").param("category",cat).param("price","10")
                .param("description","测试").cookie(seller.session()).header("X-CSRF-Guard","1")).andExpect(status().isBadRequest());
        long before=db.queryForObject("SELECT COUNT(*) FROM goods WHERE user_id=?",Long.class,seller.id());
        MockMultipartFile fake=new MockMultipartFile("images","fake.png","image/png","not an image".getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/api/goods").file(picture("images")).file(fake).param("title","合法商品").param("category",cat)
            .param("price","10").param("description","测试").cookie(seller.session()).header("X-CSRF-Guard","1")).andExpect(status().isBadRequest());
        assertEquals(before,db.queryForObject("SELECT COUNT(*) FROM goods WHERE user_id=?",Long.class,seller.id()));
        long fileCount;
        try(var files=Files.list(UploadPaths.ensureDir().toPath())){fileCount=files.count();}
        db.execute("ALTER TABLE goods_images ADD COLUMN trade_test_required INT NOT NULL DEFAULT 0");
        try {
            db.execute("ALTER TABLE goods_images ALTER COLUMN trade_test_required DROP DEFAULT");
            mvc.perform(multipart("/api/goods").file(picture("images")).param("title","故障注入").param("category",cat)
                .param("price","10").param("description","测试数据库回滚").cookie(seller.session()).header("X-CSRF-Guard","1"))
                .andExpect(status().isBadRequest());
        } finally { db.execute("ALTER TABLE goods_images DROP COLUMN trade_test_required"); }
        assertEquals(before,db.queryForObject("SELECT COUNT(*) FROM goods WHERE user_id=?",Long.class,seller.id()));
        try(var files=Files.list(UploadPaths.ensureDir().toPath())){assertEquals(fileCount,files.count(),"DB failure cleans uploaded image");}
        MvcResult result=mvc.perform(multipart("/api/goods").file(picture("images")).file(picture("images")).param("title","合法商品").param("category",cat)
             .param("price","10").param("description","合理商品").cookie(seller.session()).header("X-CSRF-Guard","1"))
             .andExpect(status().isOk()).andExpect(jsonPath("$.status").value(Goods.STATUS_PENDING)).andReturn();
        long g=id(result,"goodsId");
        String url=goods.findById(g).getImages().get(0).getImageUrl();
        mvc.perform(get("/api/goods/"+g)).andExpect(status().isNotFound());
        mvc.perform(get(url)).andExpect(status().isNotFound());
        mvc.perform(get(url).cookie(other.session())).andExpect(status().isNotFound());
        mvc.perform(get(url).cookie(seller.session())).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith(MediaType.IMAGE_PNG));
        mvc.perform(body(put("/api/admin/goods/"+g+"/audit"),admin,Map.of("approved",true))).andExpect(status().isOk());
        mvc.perform(get(url)).andExpect(status().isOk());
        mvc.perform(get("/api/goods").param("keyword","合法").param("page","1").param("size","1")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].images.length()").value(2));
        mvc.perform(get("/api/admin/goods").cookie(admin.session()).param("page","1").param("size","1")).andExpect(status().isOk()).andExpect(jsonPath("$.size").value(1));
        mvc.perform(get("/api/admin/orders").cookie(admin.session()).param("page","1").param("size","1")).andExpect(status().isOk()).andExpect(jsonPath("$.size").value(1));
    }

    @Test void disputeEvidenceAuthorizationConcurrentRulingAndAppeal() throws Exception {
        Account seller=user("user"),buyer=user("user"),admin=user("admin"),stranger=user("user");
        Long g=goods(seller,Goods.STATUS_ON_SALE);
        long order=order(buyer,g);transition(buyer,order,OrderStateMachine.PAID);transition(seller,order,OrderStateMachine.SHIPPED);
        MvcResult create=mvc.perform(body(post("/api/disputes"),buyer,Map.of("orderId",order,"reason","未收到货","detail","测试说明")))
             .andExpect(status().isOk()).andReturn();
        long d=id(create,"disputeId");
        mvc.perform(get("/api/orders").cookie(buyer.session())).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].hasDispute").value(true));
        mvc.perform(get("/api/orders").param("role","seller").cookie(seller.session())).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].hasDispute").value(true));
        mvc.perform(get("/api/disputes/order/"+order).cookie(stranger.session())).andExpect(status().isNotFound());
        mvc.perform(get("/api/disputes/order/"+order).cookie(buyer.session())).andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].id").value(d))
            .andExpect(jsonPath("$.data[0].buyerEvidenceCount").value(1))
            .andExpect(jsonPath("$.data[0].sellerEvidenceCount").value(0))
            .andExpect(jsonPath("$.data[0].canAddEvidence").value(true))
            .andExpect(jsonPath("$.data[0].canRule").value(false))
            .andExpect(jsonPath("$.data[0].evidenceDeadline").isString());
        mvc.perform(get("/api/disputes/order/"+order).cookie(admin.session())).andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].canRule").value(false))
            .andExpect(jsonPath("$.data[0].canAddEvidence").value(false))
            .andExpect(jsonPath("$.data[0].sellerRulingOrderStatus").value(OrderStateMachine.FINISHED));
        mvc.perform(body(post("/api/disputes/"+d+"/evidence"),stranger,Map.of("kind","description","content","越权"))).andExpect(status().isNotFound());
        mvc.perform(body(post("/api/disputes/"+d+"/rule"),admin,Map.of("ruling",Dispute.RULING_BUYER,"note","等待双方"))).andExpect(status().isConflict());
        mvc.perform(multipart("/api/disputes/"+d+"/evidence/image").file(picture("file")).param("content","交付图片")
            .cookie(seller.session()).header("X-CSRF-Guard","1")).andExpect(status().isOk());
        mvc.perform(get("/api/disputes/order/"+order).cookie(admin.session())).andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].sellerEvidenceCount").value(1))
            .andExpect(jsonPath("$.data[0].canRule").value(true));
        long e=db.queryForObject("SELECT id FROM dispute_evidence WHERE dispute_id=? AND kind='image'",Long.class,d);
        String url="/api/disputes/"+d+"/evidence/"+e+"/image";
        mvc.perform(get(url).cookie(stranger.session())).andExpect(status().isNotFound());
        mvc.perform(get(url).cookie(buyer.session())).andExpect(status().isOk());
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try{
            CountDownLatch go=new CountDownLatch(1);
            List<Future<Integer>> results=new ArrayList<>();
            for(int i=0;i<2;i++)results.add(pool.submit(()->{go.await();return mvc.perform(body(post("/api/disputes/"+d+"/rule"),admin,Map.of("ruling",Dispute.RULING_BUYER,"note","核对双方证据后的测试裁决"))).andReturn().getResponse().getStatus();}));
            go.countDown();
            assertEquals(1,List.of(results.get(0).get(20,TimeUnit.SECONDS),results.get(1).get(20,TimeUnit.SECONDS)).stream().filter(x->x==200).count());
            assertEquals(OrderStateMachine.REFUNDED,orders.findById(order).getStatus());
            assertEquals(Goods.STATUS_ON_SALE,goods.findById(g).getStatus());
            assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM dispute_evidence WHERE dispute_id=? AND kind='ruling'",Integer.class,d));
        }finally{pool.shutdownNow();}
        mvc.perform(body(post("/api/disputes/"+d+"/appeal"),seller,Map.of("content","请求复核"))).andExpect(status().isOk());
        mvc.perform(body(post("/api/disputes/"+d+"/appeal"),seller,Map.of("content","重复申诉"))).andExpect(status().isConflict());
        mvc.perform(body(post("/api/disputes/"+d+"/appeal-response"),admin,Map.of("content","已复核证据"))).andExpect(status().isOk());
        mvc.perform(get("/api/disputes").cookie(buyer.session())).andExpect(status().isOk()).andExpect(jsonPath("$.data[0].evidence").isArray());
        mvc.perform(get("/api/disputes/order/"+order).cookie(seller.session())).andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].canAddEvidence").value(false))
            .andExpect(jsonPath("$.data[0].canAppeal").value(false))
            .andExpect(jsonPath("$.data[0].evidence[?(@.kind == 'appeal_response')]").isNotEmpty());
        assertEquals(1,((Number)credit.summaryOf(seller.id()).get("adverseRulings")).intValue());
    }

    @Test void refundOriginAndLegacyPrivacyRetention() throws Exception {
        Account seller=user("user"),buyer=user("user");
        Long g=goods(seller,Goods.STATUS_ON_SALE);
        long order=order(buyer,g);
        db.update("UPDATE orders SET receiver='legacy receipt',phone='12345678901',address='legacy address',shipping_data_version=0 WHERE id=?",order);
        privacy.maintain();
        assertEquals(1,db.queryForObject("SELECT shipping_data_version FROM orders WHERE id=?",Integer.class,order));
        assertTrue(db.queryForObject("SELECT receiver FROM orders WHERE id=?",String.class,order).startsWith("enc:v1:"));
        mvc.perform(get("/api/orders").cookie(buyer.session())).andExpect(status().isOk()).andExpect(jsonPath("$[0].receiver").value("legacy receipt"));
        transition(buyer,order,OrderStateMachine.PAID);
        LocalDateTime paid=orders.findById(order).getPaidAt();
        transition(buyer,order,OrderStateMachine.REFUNDING);
        mvc.perform(body(put("/api/orders/"+order+"/status"),seller,Map.of("status",OrderStateMachine.SHIPPED))).andExpect(status().isConflict());
        transition(seller,order,OrderStateMachine.PAID);
        assertEquals(paid,orders.findById(order).getPaidAt());
        transition(buyer,order,OrderStateMachine.REFUNDING);
        // Independent moderation/admin status must not be overwritten by refund.
        db.update("UPDATE goods SET status='已下架' WHERE id=?",g);
        transition(seller,order,OrderStateMachine.REFUNDED);
        assertEquals(Goods.STATUS_OFF,goods.findById(g).getStatus());
        db.update("UPDATE orders SET settled_at=NULL, created_at=? WHERE id=?",LocalDateTime.now().minusDays(181),order);
        privacy.maintain();
        assertNotNull(db.queryForObject("SELECT receiver FROM orders WHERE id=?",String.class,order),
                "unknown legacy terminal date must not be inferred from creation date");
        db.update("UPDATE orders SET settled_at=? WHERE id=?",LocalDateTime.now().minusDays(181),order);
        privacy.maintain();
        assertNull(db.queryForObject("SELECT receiver FROM orders WHERE id=?",String.class,order));
        assertNull(db.queryForObject("SELECT phone FROM orders WHERE id=?",String.class,order));
    }

    @Test void categoryCascadeAndTrustedCounterpartyRisk() throws Exception {
        Account seller=user("user"),buyer=user("user"),admin=user("admin");
        // Test fixture only; identity workflow itself is independently tested.
        db.update("UPDATE users SET verified=1,verification_status='APPROVED' WHERE id=?",buyer.id());
        for(int i=0;i<3;i++){
            long oid=order(buyer,goods(seller,Goods.STATUS_ON_SALE));
            transition(buyer,oid,OrderStateMachine.PAID);
            transition(seller,oid,OrderStateMachine.SHIPPED);
            transition(buyer,oid,OrderStateMachine.FINISHED);
            mvc.perform(body(post("/api/reviews"),buyer,Map.of("orderId",oid,"score",5))).andExpect(status().isOk());
        }
        assertEquals(1,((Number)credit.summaryOf(seller.id()).get("trustedCounterparties")).intValue());
        assertEquals(3,((Number)credit.summaryOf(seller.id()).get("reviewCount")).intValue());
        mvc.perform(get("/api/admin/risk/signals").cookie(admin.session())).andExpect(status().isOk())
            .andExpect(jsonPath("$.repeatedPairs").isArray());
        // Rename a dedicated category with ON UPDATE CASCADE, not any existing common category.
        Category c=new Category();c.setName("分类"+UUID.randomUUID().toString().substring(0,8));c.setEmoji("📦");c.setSortOrder(1000);c.setCreatedAt(LocalDateTime.now());categories.insert(c);
        Goods g=new Goods();g.setTitle("分类测试");g.setCategory(c.getName());g.setPrice(java.math.BigDecimal.ONE);g.setDescription("测试");g.setUserId(seller.id());g.setStatus(Goods.STATUS_ON_SALE);g.setCreatedAt(LocalDateTime.now());goods.insert(g);
        String newName="更名"+UUID.randomUUID().toString().substring(0,8);
        mvc.perform(body(put("/api/admin/categories/"+c.getId()),admin,Map.of("name",newName,"emoji","📦"))).andExpect(status().isOk());
        assertEquals(newName,goods.findById(g.getId()).getCategory());
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->db.update("UPDATE goods SET category='不存在的分类' WHERE id=?",g.getId()));
    }

    @Test void catalogSearchUsesCurrentSqlAfterApprovalRefundRelistDespiteNonemptyStaleAi() throws Exception {
        Account seller=user("user"),buyer=user("user"),admin=user("admin");
        Long fresh=goods(seller,Goods.STATUS_PENDING),other=goods(seller,Goods.STATUS_ON_SALE);
        Long hidden=goods(seller,Goods.STATUS_SOLD);
        String title="实时课本"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        String course="CS"+UUID.randomUUID().toString().replace("-","").substring(0,10);
        String category=goods.findById(fresh).getCategory();
        db.update("UPDATE goods SET title=?,course_code=? WHERE id=?",title,course,fresh);
        db.update("UPDATE goods SET title=? WHERE id=?",title+" 相似候选",other);
        db.update("UPDATE goods SET title=? WHERE id=?",title+" 已售不应显示",hidden);
        // Force the real MySQL search to run against deliberately stale AI results;
        // the exact listing is absent from the AI index even after approval.
        when(ai.searchDetailed(anyString(),anyInt(),isNull())).thenReturn(new AiClient.SearchResult(
                List.of(Map.of("goodsId",other,"score",0.99),Map.of("goodsId",hidden,"score",0.98)), "tfidf"));
        mvc.perform(get("/api/ai/search").param("keyword",title).param("topK","1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(other));
        mvc.perform(body(put("/api/admin/goods/"+fresh+"/audit"),admin,Map.of("approved",true)))
                .andExpect(status().isOk());
        // No polling or waiting for the outbox worker: database state is authoritative now.
        mvc.perform(get("/api/ai/search").param("keyword",title).param("topK","1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(fresh))
                .andExpect(jsonPath("$.hasMore").value(true));
        mvc.perform(get("/api/ai/search").param("keyword",title).param("topK","1").param("page","2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(other));
        mvc.perform(get("/api/ai/search").param("keyword",course).param("category",category).param("topK","1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(fresh));
        mvc.perform(get("/api/goods").param("keyword",title).param("category",category).param("size","1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(fresh));
        mvc.perform(get("/api/ai/search").param("keyword",title).param("category","不存在的分类"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(get("/api/ai/search").param("keyword",title).param("maxPrice","0"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        long oid=order(buyer,fresh);
        when(ai.searchDetailed(anyString(),anyInt(),isNull())).thenReturn(new AiClient.SearchResult(
                List.of(Map.of("goodsId",fresh,"score",1.0),Map.of("goodsId",other,"score",0.9),
                Map.of("goodsId",hidden,"score",0.8)), "tfidf"));
        mvc.perform(get("/api/ai/search").param("keyword",title).param("topK","12"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[?(@.id == "+fresh+")]").isEmpty())
                .andExpect(jsonPath("$.data[?(@.id == "+hidden+")]").isEmpty());
        transition(buyer,oid,OrderStateMachine.PAID);
        transition(buyer,oid,OrderStateMachine.REFUNDING);
        transition(seller,oid,OrderStateMachine.REFUNDED);
        when(ai.searchDetailed(anyString(),anyInt(),isNull())).thenReturn(new AiClient.SearchResult(
                List.of(Map.of("goodsId",other,"score",0.99)), "tfidf"));
        mvc.perform(get("/api/ai/search").param("keyword",title).param("topK","1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(fresh));
        mvc.perform(body(put("/api/goods/"+fresh+"/status"),seller,Map.of("status","已下架")))
                .andExpect(status().isOk());
        mvc.perform(body(put("/api/goods/"+fresh+"/status"),seller,Map.of("status","在售")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/ai/search").param("keyword",title).param("topK","1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(fresh));
        when(ai.searchDetailed(anyString(),anyInt(),isNull())).thenReturn(new AiClient.SearchResult(List.of(),"unavailable"));
        mvc.perform(get("/api/ai/search").param("keyword",title).param("topK","1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(fresh))
                .andExpect(jsonPath("$.semantic").value(false));
        mvc.perform(get("/api/ai/search").param("keyword","ZZQX"+UUID.randomUUID().toString().replace("-","")))
                .andExpect(status().isOk());
        String tooLong="😀".repeat(501);
        mvc.perform(get("/api/goods").param("keyword",tooLong)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/ai/search").param("keyword",tooLong)).andExpect(status().isBadRequest());
    }


    @Test void suspendedSellerExcludedEverywhereAndPendingOrdersCannotPayWhileHistoricalRemediesStay() throws Exception {
        Account seller=sessionFixture("user"),buyer=sessionFixture("user"),admin=sessionFixture("admin"),other=sessionFixture("user");
        String title="停用卖家回归"+UUID.randomUUID().toString().replace("-","").substring(0,10);
        String category=categories.findAll().get(0).getName();
        when(ai.moderate(anyString(),anyString())).thenReturn(null);
        MvcResult published=mvc.perform(multipart("/api/goods").file(picture("images")).param("title",title)
                .param("category",category).param("price","32.50").param("description","合成图片商品")
                .cookie(seller.session()).header("X-CSRF-Guard","1"))
                .andExpect(status().isOk()).andReturn();
        long listing=id(published,"goodsId");
        mvc.perform(body(put("/api/admin/goods/"+listing+"/audit"),admin,Map.of("approved",true))).andExpect(status().isOk());
        String image=goods.findById(listing).getImages().get(0).getImageUrl();
        long pendingGoods=goods(seller,Goods.STATUS_ON_SALE),scheduledGoods=goods(seller,Goods.STATUS_ON_SALE);
        MvcResult paidListing=mvc.perform(multipart("/api/goods").file(picture("images")).param("title",title+" 历史订单")
                .param("category",category).param("price","32.50").param("description","合成历史商品图片")
                .cookie(seller.session()).header("X-CSRF-Guard","1")).andExpect(status().isOk()).andReturn();
        long paidGoods=id(paidListing,"goodsId");
        mvc.perform(body(put("/api/admin/goods/"+paidGoods+"/audit"),admin,Map.of("approved",true))).andExpect(status().isOk());
        String paidImage=goods.findById(paidGoods).getImages().get(0).getImageUrl();
        long pending=order(buyer,pendingGoods),scheduled=order(buyer,scheduledGoods),paid=order(buyer,paidGoods);
        transition(buyer,paid,OrderStateMachine.PAID);
        LocalDateTime paidAt=orders.findById(paid).getPaidAt();
        when(ai.searchDetailed(anyString(),anyInt(),isNull())).thenReturn(new AiClient.SearchResult(
                List.of(Map.of("goodsId",listing,"score",1.0)), "tfidf"));
        when(ai.search(anyString(),anyInt(),any())).thenReturn(List.of(Map.of("goodsId",listing,"score",1.0)));
        mvc.perform(get("/api/goods/"+listing)).andExpect(status().isOk()).andExpect(jsonPath("$.publiclyPurchasable").value(true));
        mvc.perform(get(image)).andExpect(status().isOk());
        mvc.perform(body(post("/api/recommend"),buyer,Map.of("keyword",title)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[?(@.id == "+listing+")]").isNotEmpty());
        MvcResult wanted=mvc.perform(body(post("/api/wanted"),buyer,Map.of("title",title)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.matches[?(@.id == "+listing+")]").isNotEmpty()).andReturn();
        long wantedId=id(wanted,"wantedId");
        mvc.perform(body(put("/api/admin/users/"+seller.id()+"/status"),admin,Map.of("enabled",false)))
                .andExpect(status().isOk());
        assertFalse(users.findById(seller.id()).getEnabled());
        assertEquals(Goods.STATUS_ON_SALE,goods.findById(listing).getStatus(),"Suspension preserves approved stock/audit state");
        assertFalse(goods.findById(listing).isPubliclyPurchasable());
        mvc.perform(get("/api/goods").param("keyword",title))
                .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id == "+listing+")]").isEmpty());
        mvc.perform(get("/api/ai/search").param("keyword",title))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[?(@.id == "+listing+")]").isEmpty());
        mvc.perform(body(post("/api/recommend"),buyer,Map.of("keyword",title)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[?(@.id == "+listing+")]").isEmpty());
        mvc.perform(get("/api/wanted/"+wantedId+"/matches").cookie(buyer.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[?(@.id == "+listing+")]").isEmpty());
        mvc.perform(get("/api/wanted/match-for-goods").param("goodsId",String.valueOf(listing)).cookie(other.session()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/goods/"+listing)).andExpect(status().isNotFound());
        mvc.perform(get("/api/goods/"+listing).cookie(admin.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.publiclyPurchasable").value(false));
        mvc.perform(get(image)).andExpect(status().isNotFound());
        mvc.perform(get(image).cookie(admin.session())).andExpect(status().isOk());
        mvc.perform(get(paidImage)).andExpect(status().isNotFound());
        mvc.perform(get(paidImage).cookie(buyer.session())).andExpect(status().isOk());
        mvc.perform(get(paidImage).cookie(other.session())).andExpect(status().isNotFound());
        mvc.perform(get("/api/reviews/goods/"+listing).cookie(other.session())).andExpect(status().isNotFound());
        mvc.perform(get("/api/reviews/goods/"+paidGoods).cookie(buyer.session())).andExpect(status().isOk());
        mvc.perform(body(post("/api/orders"),buyer,orderBody(listing)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SELLER_UNAVAILABLE"));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM orders WHERE goods_id=?",Integer.class,listing));

        // Pending payment is denied without consuming any funds; buyer retains cancel until
        // the bounded reconciler closes it. The automatic scheduler may have already run.
        if(OrderStateMachine.PENDING_PAY.equals(orders.findById(pending).getStatus())) {
            MvcResult pendingList=mvc.perform(get("/api/orders").cookie(buyer.session()))
                    .andExpect(status().isOk()).andReturn();
            var pendingRow=java.util.stream.StreamSupport.stream(
                    json.readTree(pendingList.getResponse().getContentAsByteArray()).spliterator(),false)
                    .filter(row -> row.path("id").asLong()==pending).findFirst().orElseThrow();
            assertTrue(pendingRow.path("sellerAvailable").isBoolean());
            assertFalse(pendingRow.path("sellerAvailable").asBoolean());
            assertFalse(java.util.stream.StreamSupport.stream(pendingRow.path("nextActions").spliterator(),false)
                    .anyMatch(action -> OrderStateMachine.PAID.equals(action.path("status").asText())));

            MvcResult denied=mvc.perform(body(put("/api/orders/"+pending+"/status"),buyer,Map.of("status",OrderStateMachine.PAID))).andReturn();
            if(denied.getResponse().getStatus()==409) {
                assertEquals("SELLER_UNAVAILABLE",json.readTree(denied.getResponse().getContentAsByteArray()).get("code").asText());
                if(OrderStateMachine.PENDING_PAY.equals(orders.findById(pending).getStatus())) {
                    MvcResult cancel=mvc.perform(body(put("/api/orders/"+pending+"/status"),buyer,Map.of("status",OrderStateMachine.CANCELLED))).andReturn();
                    assertTrue(cancel.getResponse().getStatus()==200||OrderStateMachine.CANCELLED.equals(orders.findById(pending).getStatus()));
                }
            } else {
                assertEquals(400,denied.getResponse().getStatus());
                assertEquals(OrderStateMachine.CANCELLED,orders.findById(pending).getStatus());
            }
        }
        expiry.expire();
        assertEquals(OrderStateMachine.CANCELLED,orders.findById(pending).getStatus());
        assertEquals(OrderStateMachine.CANCELLED,orders.findById(scheduled).getStatus());
        assertEquals(Goods.STATUS_ON_SALE,goods.findById(pendingGoods).getStatus());
        assertFalse(goods.findById(scheduledGoods).isPubliclyPurchasable());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM order_state_events WHERE order_id IN (?,?) AND target_status='待发货'",Integer.class,pending,scheduled));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM order_state_events WHERE order_id=? AND target_status='已取消'",Integer.class,scheduled));
        assertEquals("系统自动关闭卖家不可交易的未付款订单",
                db.queryForObject("SELECT reason FROM order_state_events WHERE order_id=? AND target_status='已取消'",String.class,scheduled));

        // Already paid order remains accessible, unchanged, and eligible for buyer remedies.
        assertEquals(OrderStateMachine.PAID,orders.findById(paid).getStatus());
        assertEquals(paidAt,orders.findById(paid).getPaidAt());
        mvc.perform(get("/api/orders/"+paid+"/events").cookie(buyer.session())).andExpect(status().isOk());
        mvc.perform(get("/api/orders/"+paid+"/events").cookie(other.session())).andExpect(status().isNotFound());
        transition(buyer,paid,OrderStateMachine.REFUNDING);
        MvcResult dispute=mvc.perform(body(post("/api/disputes"),buyer,Map.of("orderId",paid,"reason","卖家停用","detail","测试")))
                .andExpect(status().isOk()).andReturn();
        long did=id(dispute,"disputeId");
        db.update("UPDATE disputes SET created_at=? WHERE id=?",LocalDateTime.now().minusHours(73),did);
        mvc.perform(body(post("/api/disputes/"+did+"/rule"),admin,Map.of("ruling","支持买家","note","合成停用交易复核")))
                .andExpect(status().isOk());
        assertEquals(OrderStateMachine.REFUNDED,orders.findById(paid).getStatus());
        assertEquals(paidAt,orders.findById(paid).getPaidAt());
        assertFalse(goods.findById(paidGoods).isPubliclyPurchasable());

        mvc.perform(body(put("/api/admin/users/"+seller.id()+"/status"),admin,Map.of("enabled",true)))
                .andExpect(status().isOk());
        assertEquals(Goods.STATUS_ON_SALE,goods.findById(listing).getStatus());
        mvc.perform(get("/api/goods/"+listing)).andExpect(status().isOk()).andExpect(jsonPath("$.publiclyPurchasable").value(true));
        mvc.perform(get(image)).andExpect(status().isOk());
        mvc.perform(get("/api/ai/search").param("keyword",title).param("topK","1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(listing));
        long resumed=order(buyer,listing);
        transition(buyer,resumed,OrderStateMachine.CANCELLED);
    }

    /** Hold the real InnoDB seller row lock with uncommitted disable, then release
     * only after a real HTTP handler has started. A successful stale eligibility read
     * would create/pay during the held lock or after committing disabled state. */
    private MvcResult disableWithInFlightRequest(Account seller,Callable<MvcResult> request) throws Exception {
        ExecutorService executor=Executors.newSingleThreadExecutor();
        try(java.sql.Connection connection=dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try(java.sql.PreparedStatement update=connection.prepareStatement("UPDATE users SET enabled=FALSE,disabled_at=NOW(6) WHERE id=?")){
                update.setLong(1,seller.id());assertEquals(1,update.executeUpdate());
            }
            CountDownLatch entered=new CountDownLatch(1);
            Future<MvcResult> result=executor.submit(()->{entered.countDown();return request.call();});
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            assertThrows(TimeoutException.class,()->result.get(350,TimeUnit.MILLISECONDS),
                    "New trade must wait on the actual seller row lock, not read stale eligibility");
            connection.commit();
            return result.get(15,TimeUnit.SECONDS);
        } finally { executor.shutdownNow(); }
    }

    @Test void realMysqlSellerRowLockSerializesConcurrentDisableVsCreateAndPayment() throws Exception {
        Account seller=sessionFixture("user"),buyer=sessionFixture("user"),admin=sessionFixture("admin");
        long listing=goods(seller,Goods.STATUS_ON_SALE);
        MvcResult deniedCreate=disableWithInFlightRequest(seller,()->mvc.perform(body(post("/api/orders"),buyer,orderBody(listing))).andReturn());
        assertEquals(409,deniedCreate.getResponse().getStatus(),deniedCreate.getResponse().getContentAsString());
        assertEquals("SELLER_UNAVAILABLE",json.readTree(deniedCreate.getResponse().getContentAsByteArray()).get("code").asText());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM orders WHERE goods_id=?",Integer.class,listing));
        assertEquals(Goods.STATUS_ON_SALE,goods.findById(listing).getStatus());
        mvc.perform(body(put("/api/admin/users/"+seller.id()+"/status"),admin,Map.of("enabled",true))).andExpect(status().isOk());
        long oid=order(buyer,listing);
        MvcResult deniedPay=disableWithInFlightRequest(seller,()->mvc.perform(body(put("/api/orders/"+oid+"/status"),buyer,Map.of("status",OrderStateMachine.PAID))).andReturn());
        if(deniedPay.getResponse().getStatus()==409)
            assertEquals("SELLER_UNAVAILABLE",json.readTree(deniedPay.getResponse().getContentAsByteArray()).get("code").asText());
        else {
            assertEquals(400,deniedPay.getResponse().getStatus(),deniedPay.getResponse().getContentAsString());
            assertEquals(OrderStateMachine.CANCELLED,orders.findById(oid).getStatus());
        }
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM order_state_events WHERE order_id=? AND target_status='待发货'",Integer.class,oid));
        assertNull(orders.findById(oid).getPaidAt());
        if(OrderStateMachine.PENDING_PAY.equals(orders.findById(oid).getStatus()))transition(buyer,oid,OrderStateMachine.CANCELLED);
        expiry.expire();
        assertEquals(OrderStateMachine.CANCELLED,orders.findById(oid).getStatus());
        assertEquals(Goods.STATUS_ON_SALE,goods.findById(listing).getStatus());
        assertFalse(goods.findById(listing).isPubliclyPurchasable());
        mvc.perform(body(put("/api/admin/users/"+seller.id()+"/status"),admin,Map.of("enabled",true))).andExpect(status().isOk());
        long next=order(buyer,listing);
        transition(buyer,next,OrderStateMachine.PAID);
        assertEquals(OrderStateMachine.PAID,orders.findById(next).getStatus());
        // Disable after payment has won: never implicitly refund/cancel an existing paid order.
        mvc.perform(body(put("/api/admin/users/"+seller.id()+"/status"),admin,Map.of("enabled",false))).andExpect(status().isOk());
        expiry.expire();
        assertEquals(OrderStateMachine.PAID,orders.findById(next).getStatus());
        assertNotNull(orders.findById(next).getPaidAt());
    }


    @Test void sellerReenableWinningRowLockPreventsStalePendingCleanup() throws Exception {
        Account seller=sessionFixture("user"),buyer=sessionFixture("user");
        // A background scheduler tick can already have canceled a pending reservation
        // before the controlled lock begins; retry once with a new synthetic listing
        // rather than asserting a nondeterministic outcome of that earlier transaction.
        for(int attempt=0;attempt<2;attempt++) {
            db.update("UPDATE users SET enabled=TRUE,disabled_at=NULL WHERE id=?",seller.id());
            long gid=goods(seller,Goods.STATUS_ON_SALE),oid=order(buyer,gid);
            db.update("UPDATE users SET enabled=FALSE,disabled_at=NOW(6) WHERE id=?",seller.id());
            ExecutorService pool=Executors.newSingleThreadExecutor();
            try(java.sql.Connection connection=dataSource.getConnection()) {
                connection.setAutoCommit(false);
                try(java.sql.PreparedStatement enable=connection.prepareStatement("UPDATE users SET enabled=TRUE,disabled_at=NULL WHERE id=?")) {
                    enable.setLong(1,seller.id());assertEquals(1,enable.executeUpdate());
                }
                if(!OrderStateMachine.PENDING_PAY.equals(orders.findById(oid).getStatus())) {
                    connection.commit();
                    continue; // the earlier real scheduler already won before re-enable.
                }
                Future<?> sweep=pool.submit(()->expiry.expire());
                assertThrows(TimeoutException.class,()->sweep.get(350,TimeUnit.MILLISECONDS),
                        "Cleanup must wait on the seller's in-flight re-enable row lock");
                connection.commit();
                sweep.get(15,TimeUnit.SECONDS);
                assertEquals(OrderStateMachine.PENDING_PAY,orders.findById(oid).getStatus(),
                        "Re-enabled unexpired reservation must not be canceled from stale candidate IDs");
                transition(buyer,oid,OrderStateMachine.PAID);
                assertEquals(OrderStateMachine.PAID,orders.findById(oid).getStatus());
                return;
            } finally { pool.shutdownNow(); }
        }
        fail("Could not establish synthetic pending reservation before the re-enable lock");
    }

}
