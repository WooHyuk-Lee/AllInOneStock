package com.lee.AllInOneStocks.domain.order.repository;

import com.lee.AllInOneStocks.domain.order.Order;
import com.lee.AllInOneStocks.domain.order.OrderType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import java.util.List;

public interface OrderRepository extends JpaRepository<Order, Long> {
    String FILTER = " from Order o where o.user.id = :userId and (:type is null or o.type = :type)";

    @Query(value = "select o.id" + FILTER + " order by o.id desc", countQuery = "select count(o)" + FILTER)
    Page<Long> historyIds(Long userId, OrderType type, Pageable pageable);

    @Query("select o.id" + FILTER + " and (:beforeId is null or o.id < :beforeId) order by o.id desc")
    List<Long> cursorIds(Long userId, OrderType type, Long beforeId, Pageable pageable);

    @Query("select o from Order o join fetch o.stock where o.user.id = :userId and o.id in :ids order by o.id desc")
    List<Order> historyRows(Long userId, List<Long> ids);

    java.util.Optional<Order> findByIdAndUserId(Long id, Long userId);
    java.util.Optional<Order> findByUserIdAndIdempotencyKey(Long userId, String key);
}
