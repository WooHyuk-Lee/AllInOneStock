package com.lee.AllInOneStocks.paper;

import com.lee.AllInOneStocks.kis.KisFeed;
import com.lee.AllInOneStocks.kis.KrxMarketEvidence;
import com.lee.AllInOneStocks.kis.KisPriceContract;
import com.lee.AllInOneStocks.kis.KisPriceContract.Side;
import org.springframework.stereotype.Component;
import java.time.LocalDate;
import java.time.Instant;
import java.time.ZoneId;

/** In-memory decision input only. No REST client or broker execution transport. */
@Component
public class PaperMarket {
    public static final String SYMBOL = "005930";
    private final KisFeed feed;
    private final String symbol;
    private final java.util.Map<String, PaperMarket> companions;

    /** Only explicitly bound full-fidelity feeds can supply a financial decision. */
    public final PaperMarket authority(String requested) {
        if (requested != null && shared.containsKey(requested)) return shared.get(requested);
        return symbol.equals(requested) ? this : requested == null ? null : companions.get(requested);
    }

    private java.util.Map<String,PaperMarket> shared = java.util.Map.of();
    private String sharedSource;

    /** Optional synthetic grant in a test profile. Production multi-symbol permissions are checked against the local operator ledger. */
    public interface MultiExecutionGrant { boolean permits(String symbol, String generation); }

    @org.springframework.beans.factory.annotation.Autowired
    void bindSharedFeeds(com.lee.AllInOneStocks.kis.FinancialFeeds registry,
            org.springframework.beans.factory.ObjectProvider<MultiExecutionGrant> permissions) {
        var bindings = new java.util.HashMap<String,PaperMarket>();
        var grant = permissions.getIfAvailable();
        registry.lanes().forEach((code,lane) -> bindings.put(code,new PaperMarket(lane,code) {
            @Override protected long now() { return PaperMarket.this.now(); }
            @Override protected String source() { return registry.source(); }
            @Override protected Policy policy() { return PaperMarket.this.policy(); }
            @Override protected boolean referenceSession() { return registry.referenceSession(); }
            @Override protected String permissionReason() { return PaperMarket.this.permissionReason(); }
            @Override protected boolean executionApproved() {
                if (registry.permitRequired()) return PaperMarket.this.gateB!=null && PaperMarket.this.gateB.permits(code,lane.generation());
                return grant!=null && grant.permits(code,lane.generation());
            }
        }));
        shared = java.util.Map.copyOf(bindings);
        if (!shared.isEmpty()) sharedSource = registry.source();
    }

    private com.lee.AllInOneStocks.kis.PaperGateB gateB;
    @org.springframework.beans.factory.annotation.Autowired
    public PaperMarket(KisFeed feed,com.lee.AllInOneStocks.kis.PaperGateB gateB) {
        this(feed); this.gateB=gateB;
    }
    public PaperMarket(KisFeed feed) { this(feed, SYMBOL); }
    protected PaperMarket(KisFeed feed, String symbol, PaperMarket... otherLanes) {
        this.feed = feed;
        this.symbol = symbol;
        var lanes = new java.util.HashMap<String, PaperMarket>();
        for (var lane : otherLanes) {
            if (!lane.symbol.matches("[0-9]{6}") || symbol.equals(lane.symbol)
                    || !lane.companions.isEmpty() || lanes.putIfAbsent(lane.symbol,lane) != null)
                throw new IllegalArgumentException("Invalid financial symbol binding");
        }
        companions = java.util.Map.copyOf(lanes);
    }

    public record SessionEvidence(String state, String authority, LocalDate tradingDay, long updatedAt,
                                  String generation) {}

    public enum Policy { STRICT_MARKET, QUOTE_SIMULATION }
    @org.springframework.beans.factory.annotation.Value("${paper.policy:STRICT_MARKET}")
    private Policy configuredPolicy = Policy.STRICT_MARKET;
    protected Policy policy() { return configuredPolicy; }
    protected boolean referenceSession(){return false;}
    protected String permissionReason(){return gateB!=null && gateB.stopReason()!=null?gateB.stopReason():"PAPER_NOT_AUTHORIZED";}
    protected KrxMarketEvidence.Observation observation() { return feed.marketObservation(); }
    public record Facts(String phase, String halt, String vi) {}
    public record Quote(KisPriceContract.Candidate candidate, String source, boolean available, String decision,
                        SessionEvidence evidence, long observedAt, Policy policy, Facts facts) {}

    // The local permission is consumed once, before the provider connection starts.
    protected String source() { return sharedSource == null ? "KIS" : sharedSource; }
    protected boolean executionApproved() { return gateB!=null && policy()==Policy.QUOTE_SIMULATION && gateB.active() && feed.singleRealConnection(); }
    boolean limitedSession(){return gateB!=null && !gateB.multiArmed() && gateB.active();}
    boolean multiOrderDenied(String account,String code,Side side,int qty,String generation,org.springframework.jdbc.core.JdbcTemplate db) {
        return gateB!=null && gateB.multiArmed() && !gateB.orderAllowed(account,code,side.name(),qty,generation,db);
    }
    String connectionGeneration(){return feed.generation();}
    boolean approvedAccount(String id){return gateB!=null && gateB.allowsAccount(id);}
    protected SessionEvidence evidence() { return evidenceFrom(feed.marketObservation()); }

    protected final SessionEvidence evidenceFrom(KrxMarketEvidence.Observation observation) {
        if (observation == null) return new SessionEvidence("UNKNOWN","UNVERIFIED",null,0,null);
        String state = KrxMarketEvidence.assess(feed.snapshot(),observation,now());
        Long time = observation.sourceTime();
        LocalDate day = time == null ? null : Instant.ofEpochMilli(time).atZone(ZoneId.of("Asia/Seoul")).toLocalDate();
        return new SessionEvidence(state,observation.origin().name(),day,
                time == null ? 0 : Math.min(time,observation.receivedAt()),observation.generation());
    }
    protected long now() { return System.currentTimeMillis(); }

    public Quote quote(Side side) {
        var first=priceDecision(side);
        if (!first.available()) return first;
        // Bracket the price decision with committed calendar reads, outside the market-data monitor.
        var before=feed.scheduleDecision(first.candidate().environment(),first.observedAt());
        var latest=priceDecision(side);
        if (!latest.available()) return latest;
        var after=feed.scheduleDecision(latest.candidate().environment(),latest.observedAt());
        String denial=before.denial()!=null ? before.denial() : after.denial();
        if (denial==null && (!before.equals(after) || !first.candidate().environment().equals(latest.candidate().environment())
                || !tradingDay(first.observedAt()).equals(tradingDay(latest.observedAt())))) denial="SCHEDULE_UNVERIFIED";
        if (denial==null && latest.candidate().validUntil()<now()) denial="STALE";
        if (denial==null && !executionApproved()) denial=permissionReason();
        return denial==null ? latest : new Quote(latest.candidate(),latest.source(),false,denial,latest.evidence(),
                latest.observedAt(),latest.policy(),latest.facts());
    }
    private static LocalDate tradingDay(long time) {
        return Instant.ofEpochMilli(time).atZone(ZoneId.of("Asia/Seoul")).toLocalDate();
    }
    private Quote priceDecision(Side side) {
        synchronized (feed) {
            var candidate = feed.candidate(symbol, side);
            long now = now();
            var session = evidence();
            var selected = policy();
            var event = observation();
            boolean current = event != null && candidate.generation() != null
                    && candidate.generation().equals(event.generation()) && currentObservation(event, now, candidate);
            var facts = current ? new Facts(event.phase().name(),event.halt().name(),event.vi().name())
                    : new Facts("UNKNOWN","UNKNOWN","UNKNOWN");
            String denial;
            if (selected == Policy.STRICT_MARKET) denial = rejection(candidate, session, now);
            else if (!candidate.usable()) denial = candidate.reason().name();
            else if (!executionApproved()) denial = permissionReason();
            else if (candidate.validUntil() == null || candidate.validUntil() < now) denial = "STALE";
            else denial = feed.simulationDenial(event, now);
            return new Quote(candidate, source(), denial == null, denial == null ? "AVAILABLE" : denial,
                    session, now, selected, facts);
        }
    }

    private static boolean currentObservation(KrxMarketEvidence.Observation event, long now,
                                                   KisPriceContract.Candidate candidate) {
        return candidate.environment().equals(event.environment()) && candidate.code().equals(event.symbol())
                && "KRX".equals(event.market()) && com.lee.AllInOneStocks.kis.QuoteSimulationGuard.fresh(event,now);
    }

    // The feed checks symbol, continuous session, halt, subscriptions and both snapshots under its monitor.
    private String rejection(KisPriceContract.Candidate candidate, SessionEvidence session, long now) {
        if (!candidate.usable()) return candidate.reason().name();
        if (!executionApproved()) return "PAPER_NOT_AUTHORIZED";
        if (session == null || session.authority() == null || session.authority().isBlank()
                || "UNVERIFIED".equals(session.authority()) || candidate.generation() == null
                || !candidate.generation().equals(session.generation())
                || !Instant.ofEpochMilli(now).atZone(ZoneId.of("Asia/Seoul")).toLocalDate().equals(session.tradingDay())
                || session.updatedAt() < now - 20000 || session.updatedAt() > now + 2000)
            return "SESSION_UNVERIFIED";
        if (candidate.validUntil() == null || candidate.validUntil() < now) return "STALE";
        if ("CONTINUOUS_NO_VI".equals(session.state())) return null;
        if (session.state() == null) return "SESSION_UNVERIFIED";
        return switch (session.state()) {
            case "VI", "HALTED", "HOLIDAY", "OPENING_AUCTION", "CLOSING_AUCTION", "CLOSED",
                 "UNKNOWN_DAY", "UNKNOWN" -> session.state();
            default -> "SESSION_UNVERIFIED";
        };
    }

    public KisPriceContract.Valuation valuation() { if (referenceSession() || executionApproved()) return feed.valuation(symbol);
        return new KisPriceContract.Valuation(symbol,null,source(),null,null,null,null,"UNAVAILABLE"); }
}
