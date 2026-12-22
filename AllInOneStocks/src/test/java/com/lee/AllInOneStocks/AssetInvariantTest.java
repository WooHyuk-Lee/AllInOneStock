package com.lee.AllInOneStocks;

import com.lee.AllInOneStocks.domain.account.Account;
import com.lee.AllInOneStocks.domain.holding.Holding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class AssetInvariantTest {
    @ParameterizedTest
    @NullSource
    @ValueSource(longs = {0, -1})
    void invalidMoneyNeverChangesBalance(Long amount) {
        Account account = Account.builder().balance(100L).build();
        assertThatThrownBy(() -> account.deposit(amount)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> account.withdraw(amount)).isInstanceOf(IllegalArgumentException.class);
        assertThat(account.getBalance()).isEqualTo(100L);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void invalidQuantityNeverChangesHolding(int quantity) {
        Holding holding = Holding.builder().quantity(10).avgPrice(100L).build();
        assertThatThrownBy(() -> holding.addQuantity(quantity, 100L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> holding.removeQuantity(quantity)).isInstanceOf(IllegalArgumentException.class);
        assertThat(holding.getQuantity()).isEqualTo(10);
        assertThat(holding.getAvgPrice()).isEqualTo(100L);
    }

    @Test
    void overflowingOperationsLeaveDomainObjectsUnchanged() {
        Account account = Account.builder().balance(Long.MAX_VALUE).build();
        assertThatThrownBy(() -> account.deposit(1L)).isInstanceOf(ArithmeticException.class);
        assertThat(account.getBalance()).isEqualTo(Long.MAX_VALUE);
        Holding holding = Holding.builder().quantity(Integer.MAX_VALUE).avgPrice(1L).build();
        assertThatThrownBy(() -> holding.addQuantity(1, 1L)).isInstanceOf(ArithmeticException.class);
        assertThat(holding.getQuantity()).isEqualTo(Integer.MAX_VALUE);
        assertThat(holding.getAvgPrice()).isEqualTo(1L);
    }
}
