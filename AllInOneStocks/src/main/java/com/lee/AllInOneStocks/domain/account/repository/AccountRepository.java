package com.lee.AllInOneStocks.domain.account.repository;

import com.lee.AllInOneStocks.domain.account.Account;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface AccountRepository extends JpaRepository<Account, Long> {

    // 일반 조회
    Optional<Account> findByUserId(Long userId);

    // [중요] 비관적 락을 건 조회 (쓰기 잠금)
    // 이 메서드로 조회한 트랜잭션이 끝날 때까지 다른 트랜잭션은 이 계좌를 건들지 못함.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Account a where a.user.id = :userId")
    Optional<Account> findByUserIdWithLock(@Param("userId") Long userId);
}
