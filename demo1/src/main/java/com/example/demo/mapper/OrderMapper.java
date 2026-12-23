package com.example.demo.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.example.demo.entity.Order;

@Mapper
public interface OrderMapper {

    Order findById(@Param("id") Long id);

    List<Order> findByBuyerId(@Param("buyerId") Long buyerId);

    List<Order> findBySellerId(@Param("sellerId") Long sellerId);

    List<Order> findAll();

    int insert(Order order);

    int update(Order order);

    default int save(Order order) {
        return order.getId() == null ? insert(order) : update(order);
    }
}
