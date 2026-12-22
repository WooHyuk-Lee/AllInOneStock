package com.lee.AllInOneStocks.service;

import com.lee.AllInOneStocks.global.common.OrderRejectedException;
import com.lee.AllInOneStocks.domain.account.Account;
import com.lee.AllInOneStocks.domain.account.repository.AccountRepository;
import com.lee.AllInOneStocks.domain.holding.Holding;
import com.lee.AllInOneStocks.domain.holding.repository.HoldingRepository;
import com.lee.AllInOneStocks.domain.order.Order;
import com.lee.AllInOneStocks.domain.order.OrderStatus;
import com.lee.AllInOneStocks.domain.order.OrderType;
import com.lee.AllInOneStocks.domain.order.repository.OrderRepository;
import com.lee.AllInOneStocks.domain.stock.Stock;
import com.lee.AllInOneStocks.domain.stock.repository.StockRepository;
import com.lee.AllInOneStocks.domain.user.User;
import com.lee.AllInOneStocks.domain.user.repository.UserRepository;
import com.lee.AllInOneStocks.global.security.AccountOwnership;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

@Service
@RequiredArgsConstructor
public class OrderService {

    private final jakarta.persistence.EntityManager entityManager;
    private final AccountRepository accountRepository;
    private final StockRepository stockRepository;
    private final OrderRepository orderRepository;
    private final HoldingRepository holdingRepository;
    private final UserRepository userRepository;
    private final StockService stockService;

    // 매수 주문
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Long buy(Long userId, String stockCode, int quantity) {
        return buy(userId, stockCode, quantity, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Long buy(Long userId, String stockCode, int quantity, String idempotencyKey) {
        validateInput(userId, stockCode, quantity);
        // 1. 유저 확인
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 사용자입니다."));
        AccountOwnership.requireOwner(user);

        // 2. 계좌 확인 (Lock 적용) - 동시성 문제 방지
        Account account = accountRepository.findByUserIdWithLock(userId)
                .orElseThrow(() -> new IllegalArgumentException("계좌가 존재하지 않습니다."));
        // User inverse OneToOne / OSIV may have loaded a stale Account before the lock.
        entityManager.refresh(account, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        AccountOwnership.requireOwner(account.getUser());
        Long replay = replay(userId, idempotencyKey, stockCode, quantity, OrderType.BUY);
        if (replay != null) return replay;

        // 3. 종목 및 현재가 확인
        // 주의: DB에 종목 정보("005930", "삼성전자")가 미리 저장되어 있어야 함 (Data Seeding 필요)
        Stock stock = stockRepository.findById(stockCode)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 종목입니다."));

        Long currentPrice = stockService.getCurrentPrice(stockCode);

        // 4. 총 금액 계산 및 잔액 차감
        long totalPrice = totalAmount(currentPrice, quantity);
        account.validateWithdrawal(totalPrice);

        // 5. 보유 주식 처리 (있으면 갱신, 없으면 생성)
        Holding holding = holdingRepository.findByUserAndStock(user, stock)
                .orElse(Holding.builder()
                        .user(user)
                        .stock(stock)
                        .quantity(0)
                        .avgPrice(0L)
                        .build());

        // Complete all arithmetic and business validation before changing either asset.
        holding.validateAddition(quantity, currentPrice);
        account.withdraw(totalPrice);
        holding.addQuantity(quantity, currentPrice); // 평단가 수정
        holdingRepository.save(holding);

        // 6. 주문 기록 저장
        Order order = Order.builder()
                .user(user)
                .idempotencyKey(idempotencyKey)
                .stock(stock)
                .type(OrderType.BUY)
                .price(currentPrice)
                .quantity(quantity)
                .filledQuantity(quantity) // 시장가 즉시 체결 가정
                .status(OrderStatus.FILLED)
                .build();

        return orderRepository.save(order).getId();
    }

    // 매도 주문 (Sell)
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Long sell(Long userId, String stockCode, int quantity) {
        return sell(userId, stockCode, quantity, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Long sell(Long userId, String stockCode, int quantity, String idempotencyKey) {
        validateInput(userId, stockCode, quantity);
        // 1. 유저 확인
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 사용자입니다."));
        AccountOwnership.requireOwner(user);

        // 2. 계좌 확인 (Lock 적용) - 돈이 들어와야 하므로 Lock 필요
        Account account = accountRepository.findByUserIdWithLock(userId)
                .orElseThrow(() -> new IllegalArgumentException("계좌가 존재하지 않습니다."));
        // User inverse OneToOne / OSIV may have loaded a stale Account before the lock.
        entityManager.refresh(account, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        AccountOwnership.requireOwner(account.getUser());
        Long replay = replay(userId, idempotencyKey, stockCode, quantity, OrderType.SELL);
        if (replay != null) return replay;

        // 3. 종목 및 현재가 확인
        Stock stock = stockRepository.findById(stockCode)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 종목입니다."));

        Long currentPrice = stockService.getCurrentPrice(stockCode);
        long totalAmount = totalAmount(currentPrice, quantity);

        // 4. 보유 주식 확인 (매도 가능 수량 체크)
        Holding holding = holdingRepository.findByUserAndStock(user, stock)
                .orElseThrow(() -> new OrderRejectedException("보유하지 않은 종목입니다."));

        // 5. 수량 차감 (Holding 엔티티 내부 메서드 사용)
        // holding.removeQuantity() 내부에서 수량 부족 시 예외 발생시킴
        holding.validateRemoval(quantity);
        account.validateDeposit(totalAmount);
        holding.removeQuantity(quantity);

        // (선택사항) 수량이 0이 되면 DB에서 삭제할지, 0으로 남겨둘지 결정.
        // 여기서는 0으로 남겨두고 update만 수행합니다.
        // holdingRepository.save(holding); // Dirty Checking으로 자동 저장되지만 명시적으로 작성함

        // 6. 판매 금액 입금 (Account 엔티티 내부 메서드 사용)
        account.deposit(totalAmount);

        // 7. 주문 기록 저장
        Order order = Order.builder()
                .user(user)
                .idempotencyKey(idempotencyKey)
                .stock(stock)
                .type(OrderType.SELL) // 타입: SELL
                .price(currentPrice)
                .quantity(quantity)
                .filledQuantity(quantity)
                .status(OrderStatus.FILLED)
                .build();

        return orderRepository.save(order).getId();
    }

    // Account lock serializes this user; READ_COMMITTED sees the previous commit.
    private Long replay(Long userId, String key, String code, int quantity, OrderType type) {
        if (key == null) return null; // internal legacy callers; HTTP requires a key
        if (!key.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException("Invalid idempotency key");
        return orderRepository.findByUserIdAndIdempotencyKey(userId, key).map(order -> {
            if (!order.getStock().getCode().equals(code) || order.getQuantity() != quantity || order.getType() != type)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_CONFLICT");
            return order.getId();
        }).orElse(null);
    }

    private void validateInput(Long userId, String stockCode, int quantity) {
        if (userId == null || userId <= 0 || stockCode == null
                || !stockCode.matches("[0-9A-Z]{6}") || quantity <= 0) {
            throw new IllegalArgumentException("사용자, 종목 코드, 주문 수량이 올바르지 않습니다.");
        }
    }

    public static long totalAmount(Long currentPrice, int quantity) {
        if (currentPrice == null || currentPrice <= 0) {
            throw new IllegalArgumentException("체결 가격은 양수여야 합니다.");
        }
        return Math.multiplyExact(currentPrice, (long) quantity);
    }
}
