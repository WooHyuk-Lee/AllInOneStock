package com.lee.AllInOneStocks.kis;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.time.Instant;
import java.util.Set;
import java.util.Map;
import static com.lee.AllInOneStocks.kis.KrxMarketEvidence.*;
import static org.assertj.core.api.Assertions.*;

class QuoteSimulationGuardTest {
    static final long NOW=Instant.parse("2026-11-25T01:00:00Z").toEpochMilli();
    final QuoteSimulationGuard guard=new QuoteSimulationGuard();

    KisFeed.State feed(String epoch) {
        var trade=new KisFeed.Snapshot("005930","KIS","SYNTHETIC",epoch,1,NOW,NOW,100,12,"OPEN",Map.of());
        return new KisFeed.State("005930","SYNTHETIC",epoch,1,"CONNECTED",Set.of("H0STCNT0","H0STASP0"),
                trade,null,"FRESH","FRESH","OBSERVED_PARTIAL",KrxSessionPolicy.Session.CONTINUOUS);
    }
    Observation event(String epoch,long t,Phase p,Halt h,Vi vi) {
        return new Observation(Origin.SYNTHETIC,"SYNTHETIC","KRX","005930",epoch,t,t,p,h,vi);
    }

    @ParameterizedTest @CsvSource({"CONTINUOUS,CLEAR,RELEASED","CONTINUOUS,CLEAR,UNKNOWN","UNKNOWN,CLEAR,UNKNOWN"})
    void firstObservation(Phase phase,Halt halt,Vi vi){
        var status=event("a",NOW,phase,halt,vi);
        guard.begin(true,NOW);guard.observe(feed("a"),status,NOW);
        assertThat(guard.denial(feed("a"),status,NOW)).isNull();
        assertThat(assess(feed("a"),status,NOW)).isEqualTo(vi==Vi.RELEASED?"CONTINUOUS_NO_VI":"UNKNOWN");
    }

    @ParameterizedTest @CsvSource({"CONTINUOUS,CLEAR,ACTIVE,VI","AUCTION,CLEAR,UNKNOWN,AUCTION","UNKNOWN,HALTED,UNKNOWN,HALTED"})
    void vetoSurvivesExpiryAndGenerationUntilNewSafeEvidence(Phase p,Halt h,Vi vi,String reason){
        guard.begin(true,NOW);
        guard.observe(feed("a"),event("a",NOW,p,h,vi),NOW);
        var unknown=event("b",NOW+21000,Phase.UNKNOWN,Halt.CLEAR,Vi.UNKNOWN);
        assertThat(guard.denial(feed("b"),unknown,NOW+21000)).isEqualTo(reason);
        guard.observe(feed("b"),event("a",NOW+21000,Phase.CONTINUOUS,Halt.CLEAR,Vi.RELEASED),NOW+21000);
        assertThat(guard.denial(feed("b"),unknown,NOW+21000)).isEqualTo(reason);
        var release=event("b",NOW+21001,Phase.CONTINUOUS,Halt.CLEAR,Vi.RELEASED);
        guard.observe(feed("b"),release,NOW+21001);
        assertThat(guard.denial(feed("b"),release,NOW+21001)).isNull();
    }

    @Test void expiredReleaseAndUnknownHaltDoNotBecomeInitialUnknown(){
        guard.begin(true,NOW);
        var clear=event("a",NOW,Phase.CONTINUOUS,Halt.CLEAR,Vi.RELEASED);
        guard.observe(feed("a"),clear,NOW);
        assertThat(guard.denial(feed("a"),event("a",NOW+20001,Phase.UNKNOWN,Halt.CLEAR,Vi.UNKNOWN),NOW+20001))
                .isEqualTo("STATUS_EXPIRED");
        assertThat(guard.denial(feed("a"),event("a",NOW,Phase.UNKNOWN,Halt.UNKNOWN,Vi.UNKNOWN),NOW))
                .isEqualTo("UNKNOWN_HALT");
    }
    // A current symbol-level clear does not resolve two conflicting opening-day sources.
    @Test void unresolvedOpeningDayDisagreementSurvivesRestart() {
        var day = Instant.ofEpochMilli(NOW).atZone(KisBars.SEOUL).toLocalDate();
        var review = Map.of(day,KrxSessionPolicy.Day.regular());
        var db = PaperScheduleChecksTest.database();
        var originalCalendar = new KrxSessionPolicy(review,new PaperScheduleChecks(db));
        var request=originalCalendar.beginCheck("SYNTHETIC",NOW);
        originalCalendar.completeCheck(request,NOW,false); // complete 040 says closed while the reviewed schedule says open
        var original = eligibleQuote(originalCalendar, true);
        assertThat(original.decision()).isEqualTo("SCHEDULE_CONFLICT");

        // Same reviewed inputs, same database bootstrap-claim result as after process restart.
        // No new 040 observation, review, or calendar reconciliation.
        var restarted = eligibleQuote(new KrxSessionPolicy(review,new PaperScheduleChecks(db)), false);
        assertThat(restarted.decision()).isEqualTo("SCHEDULE_CONFLICT");
        assertThat(restarted.available()).as("unreconciled 040 disagreement, decision=%s",restarted.decision()).isFalse();
    }

    private com.lee.AllInOneStocks.paper.PaperMarket.Quote eligibleQuote(KrxSessionPolicy calendar, boolean first) {
        var clock = org.mockito.Mockito.mock(java.time.Clock.class);
        org.mockito.Mockito.when(clock.millis()).thenReturn(NOW);
        var config = new KisReadOnlyConfig();
        config.enabled = true;
        config.environment = "SYNTHETIC";
        var feed = new KisFeed(org.mockito.Mockito.mock(org.springframework.messaging.simp.SimpMessagingTemplate.class),
                config,calendar,clock);
        feed.beginSimulation(first);
        long current = NOW + 5000;
        org.mockito.Mockito.when(clock.millis()).thenReturn(current);
        feed.connection("CONNECTED");
        for (String channel : Set.of("H0STCNT0","H0STASP0")) feed.acknowledged(channel,feed.generation());
        var haltCode = new com.lee.AllInOneStocks.global.websocket.KisFrameParser.TradeCodes("","N","","","","");
        feed.accept(new com.lee.AllInOneStocks.global.websocket.KisFrameParser.Event("005930",current,
                100,0,0,1,"OPEN",null,1,haltCode),current);
        var asks = java.util.Collections.nCopies(10,Map.of("price",101L,"quantity",10L));
        var bids = java.util.Collections.nCopies(10,Map.of("price",99L,"quantity",10L));
        feed.accept(new com.lee.AllInOneStocks.global.websocket.KisFrameParser.Event("005930",current,
                0,0,0,0,"UNKNOWN",Map.of("askLevels",asks,"bidLevels",bids),0),current);
        var observation = event(feed.generation(),current,Phase.CONTINUOUS,Halt.CLEAR,Vi.RELEASED);
        feed.observeSimulation(observation);
        var market = new com.lee.AllInOneStocks.paper.PaperMarket(feed) {
            @Override protected long now() { return current; }
            @Override protected Policy policy() { return Policy.QUOTE_SIMULATION; }
            @Override protected boolean executionApproved() { return true; }
            @Override protected KrxMarketEvidence.Observation observation() { return observation; }
        };
        return market.quote(KisPriceContract.Side.BUY);
    }

    @Test void restartRequiresLaterExplicitClear(){
        guard.begin(false,NOW);
        var last=event("b",NOW-100,Phase.CONTINUOUS,Halt.CLEAR,Vi.RELEASED);
        guard.observe(feed("b"),last,NOW);
        assertThat(guard.denial(feed("b"),last,NOW)).isEqualTo("RESTART_UNVERIFIED");
        var safe=event("b",NOW+2001,Phase.CONTINUOUS,Halt.CLEAR,Vi.RELEASED);
        guard.observe(feed("b"),safe,NOW+2001);
        assertThat(guard.denial(feed("b"),safe,NOW+2001)).isNull();
    }
}
