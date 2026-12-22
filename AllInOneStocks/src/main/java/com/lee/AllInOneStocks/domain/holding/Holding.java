package com.lee.AllInOneStocks.domain.holding;

import com.lee.AllInOneStocks.global.common.OrderRejectedException;
import com.lee.AllInOneStocks.global.common.BaseTimeEntity;
import com.lee.AllInOneStocks.domain.stock.Stock;
import com.lee.AllInOneStocks.domain.user.User;
import jakarta.persistence.*;
import lombok.*;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "holdings", uniqueConstraints = @UniqueConstraint(name = "uk_holding_user_stock", columnNames = {"user_id", "stock_code"}))
public class Holding extends BaseTimeEntity {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id")
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "stock_code")
    private Stock stock;

    private Integer quantity; // 보유 수량
    private Long avgPrice;    // 평단가

    @Builder
    public Holding(User user, Stock stock, Integer quantity, Long avgPrice) {
        this.user = user;
        this.stock = stock;
        this.quantity = quantity;
        this.avgPrice = avgPrice;
    }

    // 물타기 로직 (평단가 갱신)
    public void addQuantity(int count, Long currentPrice) {
        Addition addition = calculateAddition(count, currentPrice);
        this.quantity = addition.quantity();
        this.avgPrice = addition.avgPrice();
    }

    public void validateAddition(int count, Long currentPrice) {
        calculateAddition(count, currentPrice);
    }

    private Addition calculateAddition(int count, Long currentPrice) {
        validateCount(count);
        if (currentPrice == null || currentPrice <= 0 || avgPrice == null || avgPrice < 0) {
            throw new IllegalArgumentException("체결 가격과 보유 평균가는 유효해야 합니다.");
        }
        int nextQuantity = Math.addExact(this.quantity, count);
        long totalAmount = Math.addExact(Math.multiplyExact(this.quantity.longValue(), this.avgPrice),
                Math.multiplyExact((long) count, currentPrice));
        return new Addition(nextQuantity, totalAmount / nextQuantity);
    }

    public void removeQuantity(int count) {
        validateRemoval(count);
        this.quantity -= count;
        // Selling does not change the existing average purchase price.
    }

    public void validateRemoval(int count) {
        validateCount(count);
        if (this.quantity < count) {
            throw new OrderRejectedException("매도 가능한 주식 수량이 부족합니다.");
        }
    }

    private void validateCount(int count) {
        if (count <= 0 || quantity == null || quantity < 0) {
            throw new IllegalArgumentException("수량은 양수이고 보유 수량은 유효해야 합니다.");
        }
    }

    private record Addition(int quantity, long avgPrice) {}
}
