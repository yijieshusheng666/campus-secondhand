package com.example.demo.auth;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import com.example.demo.DataInitializer;
import com.example.demo.entity.User;
import com.example.demo.mapper.*;

class BootstrapPolicyTest {
    private DataInitializer initializer(UserMapper users,String stuid,String password,boolean demo,String profile) {
        DataInitializer init=new DataInitializer();
        CategoryMapper categories=mock(CategoryMapper.class);
        when(categories.countAll()).thenReturn(1L);
        GoodsMapper goods=mock(GoodsMapper.class);
        when(goods.countAll()).thenReturn(1L);
        ReflectionTestUtils.setField(init,"categoryMapper",categories);
        ReflectionTestUtils.setField(init,"goodsMapper",goods);
        ReflectionTestUtils.setField(init,"goodsImageMapper",mock(GoodsImageMapper.class));
        ReflectionTestUtils.setField(init,"userMapper",users);
        ReflectionTestUtils.setField(init,"passwordEncoder",new BCryptPasswordEncoder(4));
        ReflectionTestUtils.setField(init,"adminStuid",stuid);
        ReflectionTestUtils.setField(init,"adminPassword",password);
        ReflectionTestUtils.setField(init,"demo",demo);
        ReflectionTestUtils.setField(init,"demoPassword","demo-test-987654");
        MockEnvironment env=new MockEnvironment();env.setActiveProfiles(profile);
        ReflectionTestUtils.setField(init,"environment",env);
        return init;
    }
    @Test void blankCredentialsNeverCreateDefaultAccounts() throws Exception {
        UserMapper users=mock(UserMapper.class);
        initializer(users,"","",false,"prod").run();
        verify(users,never()).insert(any(User.class));
        verify(users,never()).updateRole(anyLong(),anyString());
    }
    @Test void existingDemotedAdminNeverRestored() throws Exception {
        UserMapper users=mock(UserMapper.class);when(users.countAll()).thenReturn(1L);
        initializer(users,"admin","strong-bootstrap-9821",false,"prod").run();
        verify(users,never()).insert(any(User.class));
        verify(users,never()).updateRole(anyLong(),anyString());
        verify(users,never()).updatePassword(anyLong(),anyString(),anyBoolean());
    }
    @Test void explicitEmptyDatabaseBootstrapUsesHashAndNoDemoAccount() throws Exception {
        UserMapper users=mock(UserMapper.class);
        initializer(users,"owner1","strong-bootstrap-9821",false,"prod").run();
        org.mockito.ArgumentCaptor<User> captured=org.mockito.ArgumentCaptor.forClass(User.class);
        verify(users,times(1)).insert(captured.capture());
        User admin=captured.getValue();
        assertEquals("owner1",admin.getStuid()); assertEquals("admin",admin.getRole());
        assertTrue(new BCryptPasswordEncoder(4).matches("strong-bootstrap-9821",admin.getPassword()));
        assertFalse(admin.getVerified());
    }
    @Test void weakOrUnpairedCredentialsAndProductionDemoRejected() {
        UserMapper users=mock(UserMapper.class);
        assertThrows(IllegalStateException.class,()->initializer(users,"admin","admin123",false,"prod").run());
        assertThrows(IllegalStateException.class,()->initializer(users,"admin","",false,"prod").run());
        assertThrows(IllegalStateException.class,()->initializer(users,"admin","strong-bootstrap-9821",true,"prod").run());
        verify(users,never()).insert(any(User.class));
    }
}
