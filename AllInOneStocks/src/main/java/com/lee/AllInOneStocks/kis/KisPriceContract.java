package com.lee.AllInOneStocks.kis;

/** Internal PAPER B input only: no endpoint, account, quantity, or order operation. */
public final class KisPriceContract {
    private KisPriceContract() {}
    public enum Side { BUY, SELL }
    public enum Reason { AVAILABLE, OFF, SYMBOL, DISCONNECTED, UNACKNOWLEDGED, NO_DATA,
        GENERATION, STALE, FUTURE, UNKNOWN_DAY, MARKET_CLOSED, HALTED, UNKNOWN_HALT,
        INVALID_BOOK, MISSING_SIDE, SOURCE, INCONSISTENT }
    public record Candidate(String code, Side side, Long price, Long availableQuantity, String source, String environment,
        String market, String generation, long version, Long sourceTime, Long receivedAt,
        Long validUntil, KrxSessionPolicy.Session session, Reason reason) {
        public boolean usable() { return reason==Reason.AVAILABLE; }
    }
    public record Valuation(String code, Long price, String source, String environment, String generation,
        Long sourceTime, Long receivedAt, String state) {}
}
