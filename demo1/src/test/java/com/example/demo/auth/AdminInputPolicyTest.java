package com.example.demo.auth;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import com.example.demo.controller.AdminManageController;
import com.example.demo.controller.CategoryController;
import com.example.demo.controller.UserController;
import com.example.demo.entity.Category;
import com.example.demo.entity.IdentityAuditRecord;
import com.example.demo.entity.User;
import com.example.demo.mapper.*;
import com.example.demo.service.*;
import com.example.demo.web.CategoryInput;

class AdminInputPolicyTest {
    @AfterEach void clearAuth() { AuthContext.clear(); }

    @Test void namesUseHanCodePointsAndOnlyInternalSingleSeparators() {
        for (String valid : List.of("李四","𠮷野","阿·甲","阿・甲","甲".repeat(10),"　甲乙　")) {
            assertNotNull(IdentityInput.realName(valid),valid);
        }
        for (String invalid : List.of("","··","・・","·甲","甲·","甲··乙","甲・·乙","甲","甲".repeat(11),"甲 乙","甲Test","😀甲")) {
            assertNull(IdentityInput.realName(invalid),invalid);
        }
        assertNull(IdentityInput.realName(12));
        assertEquals("𠮷野",IdentityInput.realName("𠮷野"));
    }

    @Test void reviewReferenceContractRejectsRawShapesAndAcceptsUnicodeBounds() {
        for (String valid : List.of("X","校方-2026-03","SCH/2026:42","𠮷".repeat(120),"A".repeat(120)," SCH-1 ","学校_编号#1")) {
            assertNotNull(IdentityInput.evidenceReference(valid),valid.length()+" UTF16");
        }
        for (String invalid : List.of("","  ","...", "https://example.invalid/fixture", "www.example.invalid",
                "//example.invalid", "tel:00000000000","A".repeat(121),"𠮷".repeat(121),
                "00000000000","０００００００００００","000-0000-0000","000000000000000","00000000000000000X",
                "原始 资料","REF\n","REF\u0000","\uD800")) {
            assertNull(IdentityInput.evidenceReference(invalid),invalid.length()+" UTF16");
        }
        assertNull(IdentityInput.evidenceReference(12));
    }

    @Test void invalidNameNeverLocksOrMutatesClaim() {
        AuthContext.set(new AuthUser(1L,"user"));
        UserMapper users=mock(UserMapper.class);
        IdentityPrivacy privacy=mock(IdentityPrivacy.class);
        UserController controller=new UserController(users,mock(CreditService.class),privacy);
        for (String invalid:List.of("··","甲··乙","甲".repeat(11))) {
            assertEquals(400,controller.verify(Map.of("realName",invalid)).getStatusCode().value());
        }
        verifyNoInteractions(users,privacy);
    }

    @Test void invalidEvidenceCannotReachPendingClaimOrWriteAudit() {
        AuthContext.set(new AuthUser(3L,"admin"));
        UserMapper users=mock(UserMapper.class);
        when(users.lockActiveAdminIds()).thenReturn(List.of(3L));
        IdentityPrivacy privacy=mock(IdentityPrivacy.class);
        AdminManageController controller=new AdminManageController();
        ReflectionTestUtils.setField(controller,"userMapper",users);
        ReflectionTestUtils.setField(controller,"identityPrivacy",privacy);
        for (Object invalid:List.of("https://example.invalid/fixture","A".repeat(121),"00000000000","０００００００００００","0-0000-000000",42)) {
            assertEquals(400,controller.verifyIdentity(1L,Map.of("approved",true,"evidenceReference",invalid)).getStatusCode().value());
        }
        verify(users,never()).findByIdForUpdate(anyLong());
        verifyNoInteractions(privacy);
        User pending=new User();pending.setId(1L);pending.setRealName("encrypted");pending.setVerificationStatus("PENDING");
        when(users.findByIdForUpdate(1L)).thenReturn(pending);
        when(privacy.reviewedClaimRecently(pending,3L)).thenReturn(true);
        when(privacy.recordDecision(eq(pending),eq(true),eq(3L),eq("R".repeat(120)),any())).thenReturn(true);
        assertEquals(200,controller.verifyIdentity(1L,Map.of("approved",true,"evidenceReference","R".repeat(120))).getStatusCode().value());
        verify(privacy).recordDecision(eq(pending),eq(true),eq(3L),eq("R".repeat(120)),any(LocalDateTime.class));
    }

    @Test void invalidLegacyEvidenceIsNotDisclosedOrDeletedAndCannotBeNewlyApproved() {
        UserMapper users=mock(UserMapper.class);
        IdentityVerificationAuditMapper audits=mock(IdentityVerificationAuditMapper.class);
        IdentityCipher cipher=new IdentityCipher("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=","");
        IdentityPrivacy privacy=new IdentityPrivacy(users,audits,mock(IdentityPrivacyEventMapper.class),
                mock(TransactionTemplate.class),cipher,0,0,0,0);
        IdentityAuditRecord row=new IdentityAuditRecord();row.setId(10L);row.setUserId(1L);row.setReviewerId(3L);row.setApproved(true);
        row.setIdentityDataVersion(1);
        String encrypted=cipher.seal("audit:10:1:3:true","https://example.invalid/history");
        row.setEvidenceReference(encrypted);
        when(audits.history(1L,20,0L)).thenReturn(List.of(row));
        when(audits.findForUpdate(10L)).thenReturn(row);
        Map<String,Object> view=privacy.reviewHistory(1L,20,0L).get(0);
        assertNull(view.get("evidenceReference"));assertEquals(true,view.get("evidenceHidden"));
        assertEquals(encrypted,row.getEvidenceReference());
        verify(audits,never()).migrate(anyLong(),anyString());
        verify(audits,never()).redactOldEvidence(any());
        User malformed=new User();malformed.setId(1L);malformed.setIdentityDataVersion(1);
        malformed.setRealName(privacy.protectName(1L,"··"));malformed.setVerificationStatus("PENDING");
        var error=assertThrows(ResponseStatusException.class,()->privacy.recordDecision(malformed,true,3L,"SCH-1",LocalDateTime.now()));
        assertEquals(409,error.getStatusCode().value());
        verifyNoInteractions(users);
        verify(audits,never()).appendEmpty(any());
    }

    @Test void categoryPolicyUnderstandsUnicodeIntegerAndOptionalFields() {
        var boundary=CategoryInput.parse(Map.of("name","𠮷".repeat(20),"emoji","📦".repeat(8),"sortOrder",999));
        assertEquals(999,boundary.sortOrder());assertEquals("📦".repeat(8),boundary.emoji());
        var defaults=CategoryInput.parse(Map.of("name","　图书　"));
        assertEquals("图书",defaults.name());assertEquals("📦",defaults.emoji());assertNull(defaults.sortOrder());
        assertEquals(0,CategoryInput.parse(Map.of("name","图书","sortOrder",0.0)).sortOrder());
        assertEquals("👨‍👩‍👧‍👦",CategoryInput.parse(Map.of("name","图书","emoji","👨‍👩‍👧‍👦")).emoji());
        for (Map<String,Object> bad : List.<Map<String,Object>>of(Map.of("name","甲".repeat(21)),Map.of("name","图书","emoji","📦".repeat(9)),
                Map.of("name","图书","emoji","x".repeat(21)),Map.of("name","图书","emoji",42),
                Map.of("name","图书","sortOrder",-1),Map.of("name","图书","sortOrder",1000),Map.of("name","图书","sortOrder",1.5),Map.of("name","图书","sortOrder","1"),
                Map.of("name","甲\u0000乙"),Map.of("name","图书","emoji","\uD800"))) {
            assertThrows(IllegalArgumentException.class,()->CategoryInput.parse(bad));
        }
    }

    @Test void categoryCreateAndEditInvalidPayloadDoNotReachMapper() {
        CategoryMapper categories=mock(CategoryMapper.class);
        CategoryController controller=new CategoryController();
        ReflectionTestUtils.setField(controller,"categoryMapper",categories);
        for (Map<String,Object> bad:List.<Map<String,Object>>of(Map.of("name","图书","emoji","x".repeat(21)),Map.of("name","图书","sortOrder",-1),Map.of("name","图书","sortOrder",1000))) {
            assertEquals(400,controller.create(bad).getStatusCode().value());
            assertEquals(400,controller.update(7L,bad).getStatusCode().value());
        }
        verifyNoInteractions(categories);
        when(categories.insert(any(Category.class))).thenAnswer(inv->{Category c=inv.getArgument(0);c.setId(7L);return 1;});
        assertEquals(200,controller.create(Map.of("name","图书","emoji","📦".repeat(8),"sortOrder",999)).getStatusCode().value());
        verify(categories).insert(argThat(c->c.getSortOrder()==999&&c.getEmoji().equals("📦".repeat(8))));
    }
}
