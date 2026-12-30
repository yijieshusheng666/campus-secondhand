package com.example.demo.auth;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import com.example.demo.controller.*;
import com.example.demo.entity.User;
import com.example.demo.entity.Goods;
import com.example.demo.entity.Message;
import com.example.demo.mapper.*;
import com.example.demo.service.CreditService;

class AuthBoundaryMvcTest {
    static final String STRONG="secure-pass-482739";
    Map<Long,User> usersData;
    Map<String,Long> active;
    UserMapper users;
    AuthSessionMapper sessionMapper;
    TokenService tokens;
    AuthSessionService sessions;
    BCryptPasswordEncoder hashes;
    MessageMapper messages;
    GoodsMapper goods;
    MockMvc mvc;
    com.example.demo.service.IdentityCipher identityCipher;

    @RestController static class Probe {
        @GetMapping("/api/admin/probe") Map<String,Object> admin(){return Map.of("actor",AuthContext.requireUserId());}
        @GetMapping("/api/goods/mine") Map<String,Object> mine(){return Map.of("actor",AuthContext.requireUserId());}
        @GetMapping("/api/goods/{id}") Map<String,Object> item(){return Map.of("ok",true);}
        @PostMapping("/api/ai/chat") Map<String,Object> ai(){return Map.of("ok",true);}
        @GetMapping("/api/ai/health") Map<String,Object> health(){return Map.of("ok",true);}
        @GetMapping("/api/ai/search") Map<String,Object> search(){return Map.of("ok",true);}
    }
    @BeforeEach void setup() {
        usersData=new ConcurrentHashMap<>();active=new ConcurrentHashMap<>();
        users=mock(UserMapper.class);sessionMapper=mock(AuthSessionMapper.class);
        messages=mock(MessageMapper.class);goods=mock(GoodsMapper.class);
        CreditService credit=mock(CreditService.class);
        when(credit.summaryOf(anyLong())).thenReturn(Map.of("creditScore",60));
        hashes=new BCryptPasswordEncoder(4);
        User buyer=user(1L,"student1","user",STRONG),seller=user(2L,"student2","user",STRONG),
                admin=user(3L,"admin3","admin",STRONG),old=user(4L,"admin","admin","admin123");
        for(User u:List.of(buyer,seller,admin,old))usersData.put(u.getId(),u);
        when(users.findById(anyLong())).thenAnswer(i->usersData.get(i.getArgument(0)));
        when(users.findEnabledById(anyLong())).thenAnswer(i->{User u=usersData.get(i.getArgument(0));return u==null?null:u.getEnabled();});
        when(users.findByIdForUpdate(anyLong())).thenAnswer(i->usersData.get(i.getArgument(0)));
        when(users.findByStuidForUpdate(anyString())).thenAnswer(i->usersData.values().stream().filter(u->u.getStuid().equals(i.getArgument(0))).findFirst().orElse(null));
        when(users.updatePassword(anyLong(),anyString(),anyBoolean())).thenAnswer(i->{
            User u=usersData.get(i.getArgument(0));u.setPassword(i.getArgument(1));u.setMustChangePassword(i.getArgument(2));return 1;
        });
        when(users.submitVerification(anyLong(),anyString(),any(LocalDateTime.class))).thenReturn(1);
        when(sessionMapper.insert(anyString(),anyLong(),any(LocalDateTime.class))).thenAnswer(i->{active.put(i.getArgument(0),i.getArgument(1));return 1;});
        when(sessionMapper.isActive(anyString(),anyLong(),any(LocalDateTime.class))).thenAnswer(i->Objects.equals(active.get(i.getArgument(0)),i.getArgument(1))?1:0);
        when(sessionMapper.delete(anyString(),anyLong())).thenAnswer(i->active.remove(i.getArgument(0),i.getArgument(1))?1:0);
        when(sessionMapper.deleteByUserId(anyLong())).thenAnswer(i->{active.values().removeIf(x->x.equals(i.getArgument(0)));return 1;});
        tokens=new TokenService("test-auth-signing-key-346929a153122b7f9f9",3600);
        sessions=new AuthSessionService(tokens,sessionMapper);
        RequestRateLimiter rate=new RequestRateLimiter();
        AuthCookie cookies=new AuthCookie(tokens,true,new MockEnvironment());
        SecurityOrigins origins=new SecurityOrigins("https://campus.example","https://campus.example");
        AuthInterceptor interceptor=new AuthInterceptor(tokens,users,sessions,rate,origins);
        identityCipher=new com.example.demo.service.IdentityCipher("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=","");
        var identityPrivacy=new com.example.demo.service.IdentityPrivacy(users,mock(IdentityVerificationAuditMapper.class),
                mock(IdentityPrivacyEventMapper.class),mock(org.springframework.transaction.support.TransactionTemplate.class),
                identityCipher,0,0,0,0);
        mvc=MockMvcBuilders.standaloneSetup(new AuthController(users,hashes,sessions,cookies,rate),
                new UserController(users,credit,identityPrivacy),new MessageController(messages,goods,users),new Probe())
                .addInterceptors(interceptor).build();
    }
    private User user(long id,String sid,String role,String password) {
        User u=new User();u.setId(id);u.setStuid(sid);u.setUsername("User"+id);u.setRole(role);
        u.setRealName("张三");u.setEnabled(true);u.setPassword(hashes.encode(password));return u;
    }
    private Cookie session(long id) { return new Cookie(AuthCookie.NAME,sessions.issue(usersData.get(id))); }
    private MvcResult login(String sid,String pw) throws Exception {
        return mvc.perform(post("/api/login").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("stuid",sid).param("password",pw).header("X-CSRF-Guard","1")
                .header("Origin","https://campus.example")).andReturn();
    }

    @Test void publicDetailDoesNotGeneralizeToPrivateMineOrAdmin() throws Exception {
        mvc.perform(get("/api/goods/1")).andExpect(status().isOk());
        mvc.perform(get("/api/goods/mine")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/probe").cookie(session(1))).andExpect(status().isForbidden());
        Cookie admin=session(3);
        mvc.perform(get("/api/admin/probe").cookie(admin)).andExpect(status().isOk()).andExpect(jsonPath("$.actor").value(3));
        usersData.get(3L).setRole("user");
        mvc.perform(get("/api/admin/probe").cookie(admin)).andExpect(status().isForbidden());
        assertNull(AuthContext.userIdOrNull());
    }
    @Test void selfPrivateFieldsAndPublicPrivacy() throws Exception {
        mvc.perform(get("/api/users/1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.stuid").doesNotExist()).andExpect(jsonPath("$.role").doesNotExist())
                .andExpect(jsonPath("$.password").doesNotExist()).andExpect(jsonPath("$.realNameMasked").value(""));
        mvc.perform(get("/api/users/1").cookie(session(2))).andExpect(jsonPath("$.stuid").doesNotExist());
        mvc.perform(get("/api/users/1").cookie(session(1))).andExpect(jsonPath("$.stuid").value("student1"));
    }
    @Test void loginRejectsCrossSiteAndMissingGuardAndLegacyDefault() throws Exception {
        mvc.perform(post("/api/login").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("stuid","student1").param("password",STRONG))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_REJECTED"));
        mvc.perform(post("/api/login").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("stuid","student1").param("password",STRONG).header("X-CSRF-Guard","1").header("Origin","https://evil.example"))
                .andExpect(status().isForbidden());
        assertTrue(login("admin","admin123").getResponse().getContentAsString().contains("false"));
        assertTrue(active.isEmpty());
        String missing=login("nobody123","incorrect1").getResponse().getContentAsString();
        String wrong=login("student1","incorrect1").getResponse().getContentAsString();
        assertEquals(missing,wrong,"Failed logins must not reveal whether the account exists");
    }
    @Test void loginCookieNotJsonTokenAndLogoutRevokesIt() throws Exception {
        MvcResult result=login("student1",STRONG);
        String set=result.getResponse().getHeader("Set-Cookie");
        assertNotNull(set);
        assertTrue(set.contains("HttpOnly") && set.contains("Secure") && set.contains("SameSite=Strict") && set.contains("Path=/"));
        assertFalse(result.getResponse().getContentAsString().contains("\"token\""));
        String signed=set.substring((AuthCookie.NAME+"=").length(),set.indexOf(';'));
        Cookie cookie=new Cookie(AuthCookie.NAME,signed);
        mvc.perform(get("/api/auth/me").cookie(cookie)).andExpect(status().isOk()).andExpect(jsonPath("$.user.id").value(1));
        mvc.perform(post("/api/auth/logout").header("X-CSRF-Guard","1").cookie(cookie))
                .andExpect(status().isOk()).andExpect(header().string("Set-Cookie",org.hamcrest.Matchers.containsString("Max-Age=0")));
        mvc.perform(get("/api/auth/me").cookie(cookie)).andExpect(status().isUnauthorized());
        assertTrue(active.isEmpty());
    }
    @Test void hashChangeInvalidatesTokenAndForcedChangeBlocksTrade() throws Exception {
        Cookie stale=session(1);
        usersData.get(1L).setPassword(hashes.encode("reset-password-1293"));
        mvc.perform(get("/api/auth/me").cookie(stale)).andExpect(status().isUnauthorized());
        usersData.get(1L).setMustChangePassword(true);
        Cookie temp=session(1);
        mvc.perform(get("/api/goods/mine").cookie(temp)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));
        mvc.perform(post("/api/auth/change-password").cookie(temp).header("X-CSRF-Guard","1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"currentPassword\":\"reset-password-1293\",\"newPassword\":\"new-password-19742\"}"))
                .andExpect(status().isOk());
        assertFalse(usersData.get(1L).getMustChangePassword());
        mvc.perform(get("/api/auth/me").cookie(temp)).andExpect(status().isUnauthorized());
        assertTrue(active.isEmpty());
    }
    @Test void accountRateLimitAndAiRateLimit() throws Exception {
        for(int i=0;i<5;i++)assertEquals(200,login("student1","incorrect1").getResponse().getStatus());
        assertEquals(429,login("student1",STRONG).getResponse().getStatus());
        for(int i=0;i<20;i++)mvc.perform(post("/api/ai/chat").cookie(session(2)).header("X-CSRF-Guard","1")).andExpect(status().isOk());
        mvc.perform(post("/api/ai/chat").cookie(session(2)).header("X-CSRF-Guard","1")).andExpect(status().isTooManyRequests());
    }
    @Test void healthHasIndependentBoundedQuotaAndNeverDrainsSharedIpSearch() throws Exception {
        for(int i=0;i<120;i++) mvc.perform(get("/api/ai/health")).andExpect(status().isOk());
        mvc.perform(get("/api/ai/health")).andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));
        // Even after an exhausted health budget, preserve all original search admissions.
        for(int i=0;i<180;i++) mvc.perform(get("/api/ai/search")).andExpect(status().isOk());
        mvc.perform(get("/api/ai/search")).andExpect(status().isTooManyRequests());
        mvc.perform(post("/api/ai/chat").header("X-CSRF-Guard","1")).andExpect(status().isOk());
    }
    @Test void submitIdentityOnlyCreatesPendingAndNotVerified() throws Exception {
        mvc.perform(post("/api/user/verify").cookie(session(1)).header("X-CSRF-Guard","1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"realName\":\"李四\",\"verified\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.verified").value(false))
                .andExpect(jsonPath("$.verificationStatus").value("PENDING"));
        var encrypted=org.mockito.ArgumentCaptor.forClass(String.class);
        verify(users).submitVerification(eq(1L),encrypted.capture(),any(LocalDateTime.class));
        assertFalse(encrypted.getValue().contains("李四"));
        assertEquals("李四",identityCipher.open("user:1:name",encrypted.getValue()));
        assertFalse(usersData.get(1L).getVerified());
    }
    @Test void messagesRequireSellerPeerAndActualRelationship() throws Exception {
        Goods item=new Goods();item.setId(7L);item.setUserId(2L);item.setStatus(Goods.STATUS_ON_SALE);item.setTitle("Demo");
        when(goods.findById(7L)).thenReturn(item);when(messages.insert(any(Message.class))).thenReturn(1);
        Cookie buyer=session(1),seller=session(2);
        mvc.perform(post("/api/messages").cookie(buyer).header("X-CSRF-Guard","1").contentType(MediaType.APPLICATION_JSON)
                .content("{\"goodsId\":7,\"toUserId\":3,\"content\":\"spam\"}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/messages").cookie(seller).header("X-CSRF-Guard","1").contentType(MediaType.APPLICATION_JSON)
                .content("{\"goodsId\":7,\"toUserId\":1,\"content\":\"spam\"}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/messages").cookie(buyer).header("X-CSRF-Guard","1").contentType(MediaType.APPLICATION_JSON)
                .content("{\"goodsId\":7,\"toUserId\":2,\"content\":\"hello\"}")).andExpect(status().isOk());
        verify(messages).insert(argThat(m->m.getFromUserId().equals(1L)&&m.getToUserId().equals(2L)));
        mvc.perform(get("/api/messages").cookie(buyer).param("goodsId","7").param("peerId","2").param("size","1000"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/messages/conversations").cookie(buyer).param("page","2").param("size","20"))
                .andExpect(status().isOk());
        verify(messages).findConversations(1L,20,20L);
    }
    @Test void authorizedConversationAdvertisesOnlyCurrentRecipientCapability() throws Exception {
        Goods item=new Goods();item.setId(7L);item.setUserId(2L);item.setStatus(Goods.STATUS_ON_SALE);item.setTitle("Demo");
        when(goods.findById(7L)).thenReturn(item);
        when(messages.hasConversation(7L,1L,2L)).thenReturn(1);
        Message historical=new Message();historical.setId(90L);historical.setContent("Existing chat");
        when(messages.findConversationPage(eq(7L),eq(1L),eq(2L),isNull(),eq(100))).thenReturn(List.of(historical));
        when(messages.insert(any(Message.class))).thenReturn(1);
        Cookie buyer=session(1);
        String header="X-Conversation-Recipient-Available";
        mvc.perform(get("/api/messages").cookie(buyer).param("goodsId","7").param("peerId","2"))
                .andExpect(status().isOk()).andExpect(header().string(header,"true"))
                .andExpect(header().string("Cache-Control",org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$[0].content").value("Existing chat"));
        usersData.get(2L).setEnabled(false);
        mvc.perform(get("/api/messages").cookie(buyer).param("goodsId","7").param("peerId","2"))
                .andExpect(status().isOk()).andExpect(header().string(header,"false"))
                .andExpect(jsonPath("$[0].content").value("Existing chat"));
        mvc.perform(post("/api/messages").cookie(buyer).header("X-CSRF-Guard","1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"goodsId\":7,\"toUserId\":2,\"content\":\"blocked draft\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("RECIPIENT_UNAVAILABLE"));
        verify(messages,never()).insert(any(Message.class));
        usersData.get(2L).setEnabled(true);
        mvc.perform(get("/api/messages").cookie(buyer).param("goodsId","7").param("peerId","2"))
                .andExpect(status().isOk()).andExpect(header().string(header,"true"));
        mvc.perform(post("/api/messages").cookie(buyer).header("X-CSRF-Guard","1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"goodsId\":7,\"toUserId\":2,\"content\":\"restored draft\"}"))
                .andExpect(status().isOk());
        verify(messages).insert(argThat(m->m.getContent().equals("restored draft")));
    }

    @Test void recipientCapabilityIsNotDisclosedForUnauthorizedPairs() throws Exception {
        Goods item=new Goods();item.setId(7L);item.setUserId(2L);item.setStatus(Goods.STATUS_ON_SALE);
        when(goods.findById(7L)).thenReturn(item);
        Cookie buyer=session(1), seller=session(2);
        String header="X-Conversation-Recipient-Available";
        usersData.get(3L).setEnabled(false);
        mvc.perform(get("/api/messages").cookie(seller).param("goodsId","7").param("peerId","3"))
                .andExpect(status().isForbidden()).andExpect(header().doesNotExist(header));
        mvc.perform(post("/api/messages").cookie(seller).header("X-CSRF-Guard","1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"goodsId\":7,\"toUserId\":3,\"content\":\"unrelated\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").doesNotExist());
        usersData.get(2L).setEnabled(false);
        mvc.perform(get("/api/messages").cookie(buyer).param("goodsId","7").param("peerId","2"))
                .andExpect(status().isForbidden()).andExpect(header().doesNotExist(header));
        verify(messages,never()).insert(any(Message.class));
    }

}
