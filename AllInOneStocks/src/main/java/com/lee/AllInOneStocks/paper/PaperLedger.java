package com.lee.AllInOneStocks.paper;

import com.lee.AllInOneStocks.global.common.OrderRejectedException;
import com.lee.AllInOneStocks.domain.account.Account;
import com.lee.AllInOneStocks.kis.KisPriceContract.Side;
import com.lee.AllInOneStocks.service.OrderService;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;

public record PaperLedger(long cash, int shares, long cost, long realized) {
    public static final long CAPITAL = 50_000_000L;
    public record Settlement(PaperLedger ledger, long gross, long disposedCost, long realizedDelta) {}

    public String average() {
        return shares == 0 ? null : BigDecimal.valueOf(cost)
                .divide(BigDecimal.valueOf(shares), 6, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    public Settlement fill(Side side, int quantity, long price, long fee) {
        if (quantity <= 0 || side == null || fee < 0) throw new IllegalArgumentException("INVALID_ORDER");
        long gross = OrderService.totalAmount(price, quantity);
        var funds = Account.builder().balance(cash).build();
        if (side == Side.BUY) {
            long debit = Math.addExact(gross, fee);
            funds.withdraw(debit);
            return new Settlement(new PaperLedger(funds.getBalance(), Math.addExact(shares, quantity),
                    Math.addExact(cost, debit), realized), gross, 0, 0);
        }
        if (quantity > shares || fee >= gross) throw new OrderRejectedException("INVALID_SALE");
        long proceeds = gross - fee;
        funds.deposit(proceeds);
        long disposed = BigInteger.valueOf(cost).multiply(BigInteger.valueOf(quantity))
                .divide(BigInteger.valueOf(shares)).longValueExact();
        long gain = proceeds - disposed;
        return new Settlement(new PaperLedger(funds.getBalance(), shares - quantity, cost - disposed,
                Math.addExact(realized, gain)), gross, disposed, gain);
    }
}
