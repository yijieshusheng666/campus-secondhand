package com.example.demo.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.example.demo.entity.User;

@Mapper
public interface UserMapper {

    User findById(@Param("id") Long id);

    User findByStuid(@Param("stuid") String stuid);

    List<User> findAll();

    List<User> search(@Param("kw") String kw,
                      @Param("role") String role,
                      @Param("verified") Boolean verified,
                      @Param("limit") int limit);

    int insert(User user);

    int update(User user);

    default int save(User user) {
        return user.getId() == null ? insert(user) : update(user);
    }

    long countAll();

    long countVerified();

    long countAdmins();
}
