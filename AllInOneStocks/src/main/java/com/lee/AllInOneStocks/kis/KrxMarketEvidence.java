package com.lee.AllInOneStocks.kis;

import com.lee.AllInOneStocks.global.websocket.KisFrameParser;
import java.time.Instant;
import java.time.LocalDate;

/** Independent evidence for a single symbol. No external I/O, order permission or last-good fallback. */
public final class KrxMarketEvidence {
    private KrxMarketEvidence() {}
    public enum Phase { CONTINUOUS, AUCTION, UNKNOWN }
    public enum Halt { HALTED, CLEAR, UNKNOWN }
    public enum Vi { ACTIVE, RELEASED, UNKNOWN }
    public enum Origin { TRADE, MARKET_EVENT, SYNTHETIC }

    public record Observation(Origin origin, String environment, String market, String symbol, String generation,
                              Long sourceTime, long receivedAt, Phase phase, Halt halt, Vi vi) {}

    public static Observation trade(KisFeed.Snapshot trade, KisFrameParser.TradeCodes codes) {
        if (trade == null || codes == null) return null;
        // The price field and the raw operating codes do not establish a VI release.
        return new Observation(Origin.TRADE, trade.environment(), "KRX", trade.code(), trade.generation(),
                trade.sourceTime(), trade.receivedAt(), Phase.UNKNOWN, halt(codes.halt()), Vi.UNKNOWN);
    }

    private static Halt halt(String flag) {
        return "Y".equals(flag) ? Halt.HALTED : "N".equals(flag) ? Halt.CLEAR : Halt.UNKNOWN;
    }

    /** Decode the current 11-column KRX status schema for offline replay. This TR has no event clock. */
    public record MarketEvent(String symbol, String halt, String operatingCode, String expectedOperatingCode,
                              String extension, String issueStatus, String viCode, String afterHoursVi, String exchange) {
        public static MarketEvent decode(String[] fields) {
            if (fields.length != 11 || !fields[0].matches("[0-9]{6}"))
                throw new IllegalArgumentException("Invalid KRX status record");
            return new MarketEvent(fields[0],fields[1],fields[3],fields[4],fields[5],fields[7],fields[8],fields[9],fields[10]);
        }
        public Observation observed(String environment, String generation, long receivedAt) {
            return new Observation(Origin.MARKET_EVENT,environment,"KRX",symbol,generation,null,receivedAt,
                    Phase.UNKNOWN,KrxMarketEvidence.halt(halt),Vi.UNKNOWN);
        }
    }

    public static String assess(KisFeed.State feed, Observation status, long now) {
        if (!"CONNECTED".equals(feed.connection()) || status == null || status.origin() == null
                || !feed.code().equals(status.symbol()) || !"KRX".equals(status.market())
                || !feed.environment().equals(status.environment()) || !feed.generation().equals(status.generation())
                || (status.origin() == Origin.SYNTHETIC) != "SYNTHETIC".equals(feed.environment()))
            return "UNKNOWN";
        if (feed.trade() == null || !feed.generation().equals(feed.trade().generation())
                || !"FRESH".equals(feed.tradeFreshness())) return "UNKNOWN";
        if ("HALTED".equals(feed.trade().halt())) return "HALTED";
        if (status.sourceTime() == null || !current(status.sourceTime(),now) || !current(status.receivedAt(),now)
                || status.sourceTime() > status.receivedAt()+2000 || !day(status.sourceTime()).equals(day(now))
                || !day(feed.trade().sourceTime()).equals(day(now))) return "UNKNOWN";
        if (status.halt() == Halt.HALTED) return "HALTED";
        if (status.vi() == Vi.ACTIVE) return "VI";
        if (!feed.subscriptions().containsAll(java.util.Set.of("H0STCNT0","H0STASP0"))
                || feed.market() != KrxSessionPolicy.Session.CONTINUOUS || status.phase() != Phase.CONTINUOUS
                || status.vi() != Vi.RELEASED || status.halt() != Halt.CLEAR || !"OPEN".equals(feed.trade().halt()))
            return "UNKNOWN";
        return "CONTINUOUS_NO_VI";
    }

    private static boolean current(long time,long now) { return time >= now-20000 && time <= now+2000; }
    private static LocalDate day(long time) { return Instant.ofEpochMilli(time).atZone(KisBars.SEOUL).toLocalDate(); }
}
