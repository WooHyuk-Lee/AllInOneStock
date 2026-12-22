package com.lee.AllInOneStocks;

import com.lee.AllInOneStocks.domain.account.Account;
import com.lee.AllInOneStocks.domain.holding.Holding;
import com.lee.AllInOneStocks.domain.order.Order;
import com.lee.AllInOneStocks.domain.order.OrderStatus;
import com.lee.AllInOneStocks.domain.order.OrderType;
import com.lee.AllInOneStocks.domain.stock.Stock;
import com.lee.AllInOneStocks.domain.user.User;
import com.lee.AllInOneStocks.service.OrderService;
import com.lee.AllInOneStocks.support.IsolatedApplicationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

// No test-managed transaction: assertions read committed state after the service transaction ends.
class OrderValidationIntegrationTest extends IsolatedApplicationTest {
    @Autowired OrderService orderService;
    @Autowired com.lee.AllInOneStocks.service.PortfolioService portfolio;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean com.lee.AllInOneStocks.service.MarketDataService market;

    @Autowired JdbcTemplate jdbc;
    User owner;
    Stock stock;
    Long accountId;
    Long holdingId;

    @BeforeEach
    void seed() {
        owner = users.save(User.builder().email("owner@example.test").nickname("owner").password("unused").build());
        accountId = accounts.save(Account.builder().user(owner).balance(100000L).build()).getId();
        stock = stocks.save(Stock.builder().code("005930").name("Test stock").market("KOSPI").build());
        holdingId = holdings.save(Holding.builder().user(owner).stock(stock).quantity(10).avgPrice(1000L).build()).getId();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(owner.getEmail(), null, List.of()));
        when(stockService.getCurrentPrice("005930")).thenReturn(2000L);
    }

    @ParameterizedTest @ValueSource(longs={500,1000,2000})
    void unrealizedValuationUsesCurrentPrice(long price) {
        doReturn(new com.lee.AllInOneStocks.service.MarketQuote("005930",price,"",0,0,0,"LIVE",1,1,1,true,"CONNECTED","OPEN","x"))
          .when(market).valuation("005930");
        var p=portfolio.get(owner.getEmail());
        assertThat(p.stockValue()).isEqualTo(Long.toString(price*10));
        assertThat(p.totalAssets()).isEqualTo(Long.toString(100000+price*10));
        assertThat(p.holdings().get(0).unrealizedPnl()).isEqualTo(Long.toString(price*10-10000));
    }
    @Test void unavailableQuoteDoesNotInventTotal() {
        doThrow(new IllegalArgumentException("stale")).when(market).valuation("005930");
        var p=portfolio.get(owner.getEmail());assertThat(p.complete()).isFalse();assertThat(p.totalAssets()).isNull();
    }
    @Test void zeroQuantityDoesNotRequireQuote() {
        jdbc.update("UPDATE holdings SET quantity=0");var p=portfolio.get(owner.getEmail());
        assertThat(p.stockValue()).isEqualTo("0");assertThat(p.totalAssets()).isEqualTo("100000");
    }
    @Test void largeAmountsAndZeroCostAreExact() {
        jdbc.update("UPDATE holdings SET quantity=2147483647, avg_price=0");
        doReturn(new com.lee.AllInOneStocks.service.MarketQuote("005930",Long.MAX_VALUE,"",0,0,0,"LIVE",1,1,1,true,"CONNECTED","OPEN","x"))
          .when(market).valuation("005930");
        var p=portfolio.get(owner.getEmail());
        assertThat(p.stockValue()).isEqualTo(java.math.BigInteger.valueOf(Long.MAX_VALUE).multiply(java.math.BigInteger.valueOf(Integer.MAX_VALUE)).toString());
        assertThat(p.holdings().get(0).returnPercent()).isNull();
        assertThat(com.lee.AllInOneStocks.service.PortfolioService.percent(java.math.BigInteger.ONE,java.math.BigInteger.valueOf(6))).isEqualTo("16.67");
    }

    @Test
    void persistedKeyReplaysOriginalOrderWithoutReadingChangedQuote() {
        Long id = orderService.buy(owner.getId(), "005930", 2, "replay-key");
        when(stockService.getCurrentPrice("005930")).thenThrow(new IllegalArgumentException("quote unavailable"));
        assertThat(orderService.buy(owner.getId(), "005930", 2, "replay-key")).isEqualTo(id);
        assertState(96000L, 12, 1166L, 1);
    }

    @Test
    void changedPayloadAndSideConflictWithoutChangingAssets() {
        orderService.buy(owner.getId(), "005930", 2, "conflict-key");
        assertThatThrownBy(() -> orderService.buy(owner.getId(), "005930", 3, "conflict-key"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThatThrownBy(() -> orderService.sell(owner.getId(), "005930", 2, "conflict-key"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertState(96000L, 12, 1166L, 1);
    }

    @Test
    void invalidKeyCannotChangeAssets() {
        assertThatThrownBy(() -> orderService.buy(owner.getId(), "005930", 2, "bad key"))
                .isInstanceOf(IllegalArgumentException.class);
        assertState(100000L, 10, 1000L, 0);
    }

    @Test
    void buyUpdatesCashHoldingsAndOrder() {
        Long id = orderService.buy(owner.getId(), "005930", 2);
        assertState(96000L, 12, 1166L, 1);
        Order order = orders.findById(id).orElseThrow();
        assertThat(order.getType()).isEqualTo(OrderType.BUY);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.FILLED);
        assertThat(order.getQuantity()).isEqualTo(2);
        assertThat(order.getFilledQuantity()).isEqualTo(2);
        assertThat(order.getPrice()).isEqualTo(2000L);
    }

    @Test
    void sellUpdatesCashHoldingsAndOrder() {
        Long id = orderService.sell(owner.getId(), "005930", 2);
        assertState(104000L, 8, 1000L, 1);
        assertThat(orders.findById(id).orElseThrow().getType()).isEqualTo(OrderType.SELL);
    }

    @Test
    void firstPurchaseCreatesHolding() {
        holdings.deleteAll();
        orderService.buy(owner.getId(), "005930", 1);
        assertThat(holdings.findAll()).singleElement().satisfies(h -> {
            assertThat(h.getQuantity()).isEqualTo(1);
            assertThat(h.getAvgPrice()).isEqualTo(2000L);
        });
        assertThat(accounts.findById(accountId).orElseThrow().getBalance()).isEqualTo(98000L);
    }

    @Test
    void exactBalanceAndExactHoldingQuantityAreAllowed() {
        orderService.buy(owner.getId(), "005930", 50);
        assertThat(accounts.findById(accountId).orElseThrow().getBalance()).isZero();
        orderService.sell(owner.getId(), "005930", 60);
        assertThat(holdings.findById(holdingId).orElseThrow().getQuantity()).isZero();
        assertThat(accounts.findById(accountId).orElseThrow().getBalance()).isEqualTo(120000L);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, Integer.MIN_VALUE})
    void nonPositiveQuantitiesDoNotChangeAssets(int quantity) {
        rejectBoth("005930", quantity, IllegalArgumentException.class);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "123", "0059300", "../bad", "??????", "999999"})
    void invalidOrUnknownStocksDoNotChangeAssets(String code) {
        rejectBoth(code, 1, IllegalArgumentException.class);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(longs = {0L, -1L, Long.MIN_VALUE})
    void invalidQuotesDoNotChangeAssets(Long price) {
        when(stockService.getCurrentPrice("005930")).thenReturn(price);
        rejectBoth("005930", 1, IllegalArgumentException.class);
    }

    @Test
    void unavailableQuoteDoesNotChangeAssets() {
        when(stockService.getCurrentPrice("005930")).thenThrow(new IllegalArgumentException("No quote"));
        rejectBoth("005930", 1, IllegalArgumentException.class);
    }

    @Test
    void insufficientBalanceDoesNotChangeAssets() {
        assertThatThrownBy(() -> orderService.buy(owner.getId(), "005930", 51)).isInstanceOf(IllegalArgumentException.class);
        assertUnchanged();
    }

    @Test
    void excessiveSaleDoesNotChangeAssets() {
        assertThatThrownBy(() -> orderService.sell(owner.getId(), "005930", 11)).isInstanceOf(IllegalArgumentException.class);
        assertUnchanged();
    }

    @Test
    void missingHoldingCannotBeSold() {
        holdings.deleteAll();
        assertThatThrownBy(() -> orderService.sell(owner.getId(), "005930", 1)).isInstanceOf(IllegalArgumentException.class);
        assertThat(accounts.findById(accountId).orElseThrow().getBalance()).isEqualTo(100000L);
        assertThat(holdings.count()).isZero();
        assertThat(orders.count()).isZero();
    }

    @Test
    void missingAccountRejectsBothOrders() {
        accounts.deleteAll();
        assertThatThrownBy(() -> orderService.buy(owner.getId(), "005930", 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> orderService.sell(owner.getId(), "005930", 1)).isInstanceOf(IllegalArgumentException.class);
        assertThat(accounts.count()).isZero();
        assertThat(holdings.findById(holdingId).orElseThrow().getQuantity()).isEqualTo(10);
        assertThat(orders.count()).isZero();
    }

    @Test
    void missingUserRejectsOrders() {
        assertThatThrownBy(() -> orderService.buy(Long.MAX_VALUE, "005930", 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> orderService.sell(Long.MAX_VALUE, "005930", 1)).isInstanceOf(IllegalArgumentException.class);
        assertUnchanged();
    }

    @Test
    void multiplicationOverflowRejectsBothOrders() {
        when(stockService.getCurrentPrice("005930")).thenReturn(Long.MAX_VALUE);
        rejectBoth("005930", 2, ArithmeticException.class);
    }

    @Test
    void cashAdditionOverflowDoesNotReduceHoldings() {
        jdbc.update("update accounts set balance = ? where account_id = ?", Long.MAX_VALUE, accountId);
        assertThatThrownBy(() -> orderService.sell(owner.getId(), "005930", 1)).isInstanceOf(ArithmeticException.class);
        assertState(Long.MAX_VALUE, 10, 1000L, 0);
    }

    @Test
    void quantityOverflowDoesNotWithdrawCash() {
        jdbc.update("update holdings set quantity = ? where id = ?", Integer.MAX_VALUE, holdingId);
        assertThatThrownBy(() -> orderService.buy(owner.getId(), "005930", 1)).isInstanceOf(ArithmeticException.class);
        assertState(100000L, Integer.MAX_VALUE, 1000L, 0);
    }

    @Test
    void averageCostOverflowDoesNotWithdrawCash() {
        jdbc.update("update holdings set avg_price = ? where id = ?", Long.MAX_VALUE, holdingId);
        assertThatThrownBy(() -> orderService.buy(owner.getId(), "005930", 1)).isInstanceOf(ArithmeticException.class);
        assertState(100000L, 10, Long.MAX_VALUE, 0);
    }

    @Test
    void averageCostAdditionOverflowDoesNotWithdrawCash() {
        jdbc.update("update holdings set quantity = 1, avg_price = ? where id = ?", Long.MAX_VALUE - 1000, holdingId);
        assertThatThrownBy(() -> orderService.buy(owner.getId(), "005930", 1)).isInstanceOf(ArithmeticException.class);
        assertState(100000L, 1, Long.MAX_VALUE - 1000, 0);
    }

    @Test
    void failedFirstPurchaseRollsBackNewHoldingInsert() {
        holdings.deleteAll();
        doAnswer(invocation -> {
            holdings.flush();
            accounts.flush();
            throw new DataIntegrityViolationException("Synthetic test failure");
        }).when(orders).save(any(Order.class));
        assertThatThrownBy(() -> orderService.buy(owner.getId(), "005930", 1))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(holdings.count()).isZero();
        assertThat(orders.count()).isZero();
        assertThat(accounts.findById(accountId).orElseThrow().getBalance()).isEqualTo(100000L);
    }

    @Test
    void differentAuthenticatedUserCannotOrderUsingOwnerId() {
        User other = users.save(User.builder().email("other@example.test").nickname("other").password("unused").build());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(other.getEmail(), null, List.of()));
        rejectBoth("005930", 1, AccessDeniedException.class);
    }

    @Test
    void unauthenticatedServiceInvocationIsRejected() {
        SecurityContextHolder.clearContext();
        rejectBoth("005930", 1, AccessDeniedException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void persistenceFailureRollsBackAlreadyFlushedAssetChanges(boolean buy) {
        doAnswer(invocation -> {
            // Flush modified managed assets first, then simulate order persistence failure.
            holdings.flush();
            accounts.flush();
            throw new DataIntegrityViolationException("Synthetic test failure");
        }).when(orders).save(any(Order.class));
        assertThatThrownBy(() -> {
            if (buy) orderService.buy(owner.getId(), "005930", 1);
            else orderService.sell(owner.getId(), "005930", 1);
        }).isInstanceOf(DataIntegrityViolationException.class);
        assertUnchanged();
    }

    private void rejectBoth(String code, int quantity, Class<? extends Throwable> exception) {
        assertThatThrownBy(() -> orderService.buy(owner.getId(), code, quantity)).isInstanceOf(exception);
        assertThatThrownBy(() -> orderService.sell(owner.getId(), code, quantity)).isInstanceOf(exception);
        assertUnchanged();
    }

    private void assertUnchanged() {
        assertState(100000L, 10, 1000L, 0);
    }

    private void assertState(long balance, int quantity, long average, long orderCount) {
        assertThat(accounts.findById(accountId).orElseThrow().getBalance()).isEqualTo(balance);
        Holding holding = holdings.findById(holdingId).orElseThrow();
        assertThat(holding.getQuantity()).isEqualTo(quantity);
        assertThat(holding.getAvgPrice()).isEqualTo(average);
        assertThat(orders.count()).isEqualTo(orderCount);
    }
}
