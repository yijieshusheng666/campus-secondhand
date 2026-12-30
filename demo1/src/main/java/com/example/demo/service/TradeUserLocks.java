package com.example.demo.service;

import com.example.demo.entity.User;
import com.example.demo.mapper.UserMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeSet;

/** Acquire all involved users before order/goods rows, in ascending ID order.
 * Seller suspension and new reservation/payment must share the seller row lock:
 * whichever commits first establishes the business eligibility at that point. */
public final class TradeUserLocks {
    private TradeUserLocks() { }

    public static Map<Long,User> lock(UserMapper users, Long... participants) {
        TreeSet<Long> ids = new TreeSet<>();
        for (Long id:participants) if (id!=null) ids.add(id);
        Map<Long,User> locked = new LinkedHashMap<>();
        for (Long id:ids) {
            User user=users.findByIdForUpdate(id);
            if(user!=null) locked.put(id,user);
        }
        return locked;
    }

    public static boolean enabled(User user) {
        return user!=null && Boolean.TRUE.equals(user.getEnabled());
    }
}
