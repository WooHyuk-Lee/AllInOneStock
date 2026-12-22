package com.lee.AllInOneStocks.kis;

import com.lee.AllInOneStocks.global.websocket.KisFrameParser.Event;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Server-owned subscriptions share the existing read-only socket and its session budget. */
@Component
public class FinancialFeeds {
    private final Map<String,KisFeed> lanes;
    private final String source;
    private final boolean permitRequired;
    private final boolean continuity;
    boolean observesRestrictions(String symbol){return continuity && lanes.containsKey(symbol);}
    public boolean permitRequired() { return permitRequired; }
    public boolean referenceSession(){return continuity && gate!=null && gate.active();}
    private String generation = "";

    public FinancialFeeds(KisReadOnlyConfig config, KisFeed template,
            @Value("${paper.financial-symbols:}") String requested) {
        source = config.displaySource();
        permitRequired=config.multiExecution;
        continuity=config.quoteContinuity;
        if (requested.isBlank()) { lanes = Map.of(); return; }
        var symbols = Set.of(requested.split(",", -1));
        if (!config.multiSymbol || config.gateA || config.gateB || symbols.size()>2
                || !Set.of("005930","000660").containsAll(symbols) || !config.reviewedSymbols().containsAll(symbols))
            throw new IllegalArgumentException("Invalid financial subscription scope");
        var result = new LinkedHashMap<String,KisFeed>();
        for (String symbol : symbols) result.put(symbol,template.financialLane(symbol));
        lanes = Map.copyOf(result);
    }

    private PaperGateB gate;
    @org.springframework.beans.factory.annotation.Autowired
    void attachGate(PaperGateB gate) { this.gate=gate; }

    public Map<String,KisFeed> lanes() { return lanes; }
    public String source() { return source; }

    public synchronized void connection(String epoch) {
        generation = epoch;
        if (gate!=null) gate.connection(epoch);
        lanes.forEach((code,lane)->{
            if(continuity && !epoch.isEmpty())lane.useRestrictions(gate.restrictions(code));
            lane.sharedConnection(epoch,gate==null || !gate.multiArmed() || gate.firstClaim(code));
            if(continuity && epoch.isEmpty() && (gate==null || !gate.active()))lane.endReferenceSession();
        });
    }
    public synchronized void acknowledged(String epoch, String symbol, String channel) {
        var lane = lanes.get(symbol);
        if (lane != null && !epoch.isEmpty() && generation.equals(epoch)) lane.acknowledged(channel,epoch);
    }

    // Only a source-qualified observation can enter the guard. The current KRX status
    // frame lacks a source timestamp and cannot supply a positive recovery decision.
    synchronized void marketState(KrxMarketEvidence.Observation observation) {
        if (observation == null || generation.isEmpty() || !generation.equals(observation.generation())) return;
        var lane = lanes.get(observation.symbol());
        if (lane != null) lane.observeSimulation(observation);
    }
    synchronized void rawStatus(String epoch,KrxMarketEvidence.MarketEvent event,long received){
        var lane=lanes.get(event.symbol());
        if(!continuity || lane==null || generation.isEmpty() || !generation.equals(epoch))return;
        // H0STMKO0 is the KRX event channel. No original clock/sequence or authoritative clear code.
        // An unclassified transition is a pending restriction, not a positive release.
        if("Y".equals(event.halt()) && Set.of("K","KRX").contains(event.exchange()))
            lane.observeSimulation(event.observed(lane.snapshot().environment(),epoch,received));
        else lane.uncertainEvent(received);
    }
    synchronized void invalidStatus(String epoch,long received){
        if(continuity && !epoch.isEmpty() && generation.equals(epoch))lanes.values().forEach(l->l.uncertainEvent(received));
    }
    public synchronized void event(String epoch, String channel, Event event, long received) {
        var lane = lanes.get(event.code());
        if (lane != null && !epoch.isEmpty() && generation.equals(epoch)
                && java.time.Instant.ofEpochMilli(event.timestamp()).atZone(KisBars.SEOUL).toLocalDate()
                    .equals(java.time.Instant.ofEpochMilli(received).atZone(KisBars.SEOUL).toLocalDate())
                && channel.equals(event.book()==null ? MarketSubscriptions.TRADE : MarketSubscriptions.BOOK))
            lane.acceptAcknowledged(channel,event,received,epoch);
    }
}
