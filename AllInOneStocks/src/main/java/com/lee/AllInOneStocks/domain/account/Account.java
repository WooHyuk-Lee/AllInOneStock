package com.lee.AllInOneStocks.domain.account;

import com.lee.AllInOneStocks.global.common.OrderRejectedException;
import com.lee.AllInOneStocks.domain.user.User;
import jakarta.persistence.*;
import lombok.*;

@Entity
@Getter
@Builder // Account.builder() 사용을 위해 필수
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor // Builder 사용 시 필수
@Table(name = "accounts")
public class Account {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "account_id")
    private Long id;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id")
    private User user;

    @Column(nullable = false)
    private Long balance; // 예수금 (원 단위)

    // 비즈니스 로직 (Setter 대신 메서드로 상태 변경)
    public void deposit(Long amount) {
        validateDeposit(amount);
        this.balance = Math.addExact(this.balance, amount);
    }

    public void withdraw(Long amount) {
        validateWithdrawal(amount);
        this.balance = Math.subtractExact(this.balance, amount);
    }

    public void validateDeposit(Long amount) {
        validateAmount(amount);
        Math.addExact(this.balance, amount);
    }

    public void validateWithdrawal(Long amount) {
        validateAmount(amount);
        if (this.balance < amount) {
            throw new OrderRejectedException("잔액이 부족합니다.");
        }
    }

    private void validateAmount(Long amount) {
        if (amount == null || amount <= 0 || balance == null || balance < 0) {
            throw new IllegalArgumentException("금액은 양수이고 계좌 잔액은 유효해야 합니다.");
        }
    }
}
