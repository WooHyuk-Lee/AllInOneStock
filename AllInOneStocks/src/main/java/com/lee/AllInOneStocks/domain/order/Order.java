package com.lee.AllInOneStocks.domain.order;

import com.lee.AllInOneStocks.domain.stock.Stock;
import com.lee.AllInOneStocks.domain.user.User;
import com.lee.AllInOneStocks.global.common.BaseTimeEntity;
import jakarta.persistence.*;
import lombok.*;

@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
@Table(name = "orders", uniqueConstraints = @UniqueConstraint(name = "uk_order_user_key", columnNames = {"user_id", "idempotency_key"}))
public class Order extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "order_id")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id")
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "stock_code")
    private Stock stock;

    @Column(name = "idempotency_key", length = 64)
    private String idempotencyKey;

    private Long price; // 주문 가격 (지정가)
    private Integer quantity; // 주문 수량

    private Integer filledQuantity; // 체결 수량

    @Enumerated(EnumType.STRING)
    private OrderType type; // BUY, SELL

    @Enumerated(EnumType.STRING)
    private OrderStatus status; // PENDING, PARTIAL_FILLED, FILLED, CANCELLED

}
