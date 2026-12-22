package com.lee.AllInOneStocks.paper;

import com.lee.AllInOneStocks.kis.KisPriceContract.Side;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class PaperLedgerTest {
    @Test void independentCapitalAndProfitExample() {
        var start=new PaperLedger(50_000_000,0,0,0);
        var bought=start.fill(Side.BUY,100,70_000,0).ledger().fill(Side.BUY,100,72_000,0).ledger();
        assertThat(bought.average()).isEqualTo("71000");
        var sold=bought.fill(Side.SELL,80,75_000,0);
        assertThat(sold.disposedCost()).isEqualTo(5_680_000);
        assertThat(sold.ledger()).isEqualTo(new PaperLedger(41_800_000,120,8_520_000,320_000));
        assertThat(sold.ledger().cash()+120*74000L).isEqualTo(50_680_000);
    }
    @Test void fractionalAverageAndFeesLeaveNoResidualCost() {
        var bought=new PaperLedger(1000,0,0,0).fill(Side.BUY,3,10,2).ledger();
        assertThat(bought.average()).isEqualTo("10.666667");
        var first=bought.fill(Side.SELL,1,12,1);
        var second=first.ledger().fill(Side.SELL,1,12,1);
        var last=second.ledger().fill(Side.SELL,1,13,1);
        assertThat(first.disposedCost()+second.disposedCost()+last.disposedCost()).isEqualTo(32);
        assertThat(last.ledger()).isEqualTo(new PaperLedger(1002,0,0,2));
    }
    @Test void disallowOverflowAndOverspending() {
        var p=new PaperLedger(100,0,0,0);
        assertThatThrownBy(()->p.fill(Side.BUY,2,Long.MAX_VALUE,0)).isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(()->p.fill(Side.BUY,2,51,0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->p.fill(Side.SELL,1,10,0)).isInstanceOf(IllegalArgumentException.class);
    }
}
