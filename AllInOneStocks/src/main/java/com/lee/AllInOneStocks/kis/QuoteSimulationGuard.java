package com.lee.AllInOneStocks.kis;

import java.time.Instant;
import static com.lee.AllInOneStocks.kis.KrxMarketEvidence.*;

/** Single-symbol state, accessed under the feed monitor. Reconnection never erases a veto. */
public final class QuoteSimulationGuard {
    private String held;
    private long latestVeto = Long.MIN_VALUE;
    private Observation lastExplicit;
    private boolean initialized;

    public void begin(boolean firstProcess, long startedAt) {
        if (initialized) throw new IllegalStateException("Quote session already initialized");
        initialized = true;
        if (!firstProcess) hold("RESTART_UNVERIFIED", startedAt + 2000);
    }

    void hold(String reason, long time) {
        held = reason;
        latestVeto = Math.max(latestVeto, time);
    }

    public void observe(KisFeed.State feed, Observation event, long now) {
        if (!matches(feed, event)) return;
        if (event.halt() == Halt.HALTED || event.vi() == Vi.ACTIVE || event.phase() == Phase.AUCTION) {
            hold(event.halt() == Halt.HALTED ? "HALTED" : event.vi() == Vi.ACTIVE ? "VI" : "AUCTION",
                    Math.max(event.receivedAt(), event.sourceTime() == null ? 0 : event.sourceTime()));
            return;
        }
        if (event.origin() == Origin.TRADE || event.vi() != Vi.RELEASED || !fresh(event, now)
                || !"CONTINUOUS_NO_VI".equals(KrxMarketEvidence.assess(feed, event, now))) return;
        if (lastExplicit != null && event.generation().equals(lastExplicit.generation())
                && event.sourceTime() < lastExplicit.sourceTime()) return;
        if (event.sourceTime() > latestVeto && event.receivedAt() > latestVeto) {
            lastExplicit = event;
            held = null;
        }
    }

    static boolean matches(KisFeed.State feed, Observation event) {
        return event != null && event.origin() != null && feed.connection().equals("CONNECTED")
                && feed.generation().equals(event.generation()) && feed.environment().equals(event.environment())
                && "KRX".equals(event.market()) && feed.code().equals(event.symbol())
                && (event.origin() == Origin.SYNTHETIC) == feed.environment().equals("SYNTHETIC");
    }

    public static boolean fresh(Observation e, long now) {
        return e != null && e.sourceTime() != null && e.sourceTime() >= now - 20000 && e.sourceTime() <= now + 2000
                && e.receivedAt() >= now - 20000 && e.receivedAt() <= now + 2000
                && e.sourceTime() <= e.receivedAt() + 2000
                && Instant.ofEpochMilli(e.sourceTime()).atZone(KisBars.SEOUL).toLocalDate()
                   .equals(Instant.ofEpochMilli(now).atZone(KisBars.SEOUL).toLocalDate());
    }

    public String denial(KisFeed.State feed, Observation status, long now) {
        if (!initialized) return "SESSION_UNVERIFIED";
        if (held != null) return held;
        if (!matches(feed,status) || !fresh(status,now)) return "SESSION_UNVERIFIED";
        if (status.halt() != Halt.CLEAR) return "UNKNOWN_HALT";
        if (lastExplicit != null && (!matches(feed,lastExplicit) || !fresh(lastExplicit,now))) return "STATUS_EXPIRED";
        return null;
    }
}
