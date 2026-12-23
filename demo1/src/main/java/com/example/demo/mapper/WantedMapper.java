package com.example.demo.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.example.demo.entity.Wanted;

@Mapper
public interface WantedMapper {

    Wanted findById(@Param("id") Long id);

    List<Wanted> findByUserId(@Param("userId") Long userId);

    List<Wanted> findByStatus(@Param("status") String status);

    int insert(Wanted wanted);

    int update(Wanted wanted);

    default int save(Wanted wanted) {
        return wanted.getId() == null ? insert(wanted) : update(wanted);
    }
}
