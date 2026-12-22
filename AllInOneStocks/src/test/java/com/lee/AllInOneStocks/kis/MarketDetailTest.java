package com.lee.AllInOneStocks.kis;

import com.lee.AllInOneStocks.global.websocket.KisFrameParser.Event;
import com.lee.AllInOneStocks.catalog.StockCatalog;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;

class MarketDetailTest {
    @Test void displayCreditsUseElapsedTimeAndKeepThe150msLimitPerPeer() {
        var attributes = new java.util.HashMap<String,Object>();
        long start = -500_000_000L;
        assertThat(MarketDisplaySocket.acceptCredit(attributes,start)).isTrue();
        assertThat(MarketDisplaySocket.acceptCredit(attributes,start+149_999_999L)).isFalse();
        assertThat(MarketDisplaySocket.acceptCredit(attributes,start+150_000_000L)).isTrue();
        assertThat(MarketDisplaySocket.acceptCredit(attributes,start+150_000_000L)).isFalse();
        assertThat(MarketDisplaySocket.acceptCredit(new java.util.HashMap<>(),start)).isTrue();
    }

    final MarketSubscriptions hub=new MarketSubscriptions();
    final long t=Instant.parse("2026-12-03T03:00:00Z").toEpochMilli();
    final MarketReads reads=new MarketReads(Duration.ofSeconds(5));
    @AfterEach void stop(){reads.close();}
    Event trade(String code,long time,long volume){return new Event(code,time,101,1,1,volume,"OPEN",null,1);}
    void start(String code){hub.join("peer-"+code,code);hub.reset("a");hub.commands(t);}
    void ack(String code,String channel){hub.ack("a",code,channel,true,"OPSP0000");}
    @Test void graceAndSharedSubscription(){
        start("000660");hub.join("peer2","000660");assertThat(hub.commands(t)).isEmpty();
        hub.leave("peer-000660",t);assertThat(hub.commands(t+3000)).isEmpty();
        hub.leave("peer2",t+4000);hub.join("next","000660");
        assertThat(hub.commands(t+8000)).isEmpty();hub.leave("next",t+8000);
        assertThat(hub.commands(t+10100)).hasSize(2);
        hub.ack("a","000660",MarketSubscriptions.TRADE,true,"OPSP0000");
        assertThat(hub.view("000660",t+11000).toString()).contains("RELEASE_UNCONFIRMED");
        hub.reset("");assertThat(hub.counters().get("slots")).isZero();
    }
    @Test void reservationsBoundAcrossLostReleaseAcks(){
        for(int i=0;i<4;i++)hub.join("p"+i,"00000"+i);
        hub.reset("a");assertThat(hub.commands(t)).hasSize(8);
        hub.leave("p0",t);hub.commands(t+3000);
        assertThatThrownBy(()->hub.join("p4","000004")).hasMessage("SUBSCRIPTION_LIMIT");
        hub.reset("b");assertThat(hub.commands(t+4000)).hasSize(6);hub.join("p4","000004");
        assertThat(hub.commands(t+4010)).hasSize(2);
    }
    @Test void wrongKeyOrderDuplicateDelayDayAndGeneration(){
        String code="005930";start(code);var good=trade(code,t,10);String channel=MarketSubscriptions.TRADE;
        assertThat(hub.accept("a",channel,good,t)).isFalse();
        ack(code,channel);assertThat(hub.accept("a",channel,good,t)).isTrue();
        assertThat(hub.accept("a",channel,good,t)).isFalse();
        assertThat(hub.accept("a",channel,trade(code,t-1000,11),t)).isFalse();
        assertThat(hub.accept("a",channel,trade(code,t+3000,12),t)).isFalse();
        assertThat(hub.accept("a",channel,trade("000660",t,13),t)).isFalse();
        assertThat(hub.accept("a",channel,trade(code,t+1000,14),t+30000)).isFalse();
        assertThat(hub.view(code,t+30000).toString()).contains("STALE");
        hub.reset("b");assertThat(hub.accept("a",channel,good,t)).isFalse();
        assertThat(hub.view(code,t).toString()).doesNotContain("price");
    }
    @Test void sameSecondDistinctBooksAndWrongChannel(){
        start("000660");ack("000660",MarketSubscriptions.BOOK);
        for(int i=0;i<2;i++){
            var event=new Event("000660",t,0,0,0,0,"UNKNOWN",Map.of("bid",i),0);
            assertThat(hub.accept("a",MarketSubscriptions.BOOK,event,t)).isTrue();
            assertThat(hub.accept("a",MarketSubscriptions.TRADE,event,t)).isFalse();
        }
    }
    @ParameterizedTest @ValueSource(strings={"ETF","ETN","SPAC","UNKNOWN"})
    void unsupportedProducts(String product){assertThat(new StockCatalog.Item("000660","x","","KOSPI",product,true,false,false).marketDataEligible()).isFalse();}
    @Test void explicitProviderSymbolMustMatchRequest() {
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();var row=mapper.createObjectNode();
        KisReadOnlyProvider.checkEcho(row,"005930");
        row.put("stck_shrn_iscd","000660");
        assertThatThrownBy(()->KisReadOnlyProvider.checkEcho(row,"005930")).hasMessage("Symbol mismatch");
    }
    @Test void catalogAndFinancialEligibilityIndependent(){
        var row=new StockCatalog.Item("000660","x","","KOSPI","COMMON",true,false,false);
        assertThat(row.marketDataEligible()).isTrue();assertThat(row.engineSupported()).isFalse();
        var cfg=new KisReadOnlyConfig();cfg.multiSymbol=true;cfg.reviewSymbols="005930,000660";cfg.validate();
        assertThat(cfg.permitsQuote("000660")).isTrue();assertThat(cfg.permitsQuote("000001")).isFalse();
        cfg.gateB=true;assertThatThrownBy(cfg::validate).isInstanceOf(IllegalArgumentException.class);
        assertThat(cfg.permitsQuote("000660")).isFalse();
    }
    MarketReads.Key key(String code){return new MarketReads.Key("REAL","KOSPI",code,MarketReads.Kind.SNAPSHOT,LocalDate.of(2026,12,3));}
    @Test void simultaneousReadsShareOneLoadAndResultsAreKeyed() throws Exception {
        var pool=Executors.newFixedThreadPool(24);var start=new CountDownLatch(1);
        var release=new CountDownLatch(1);var calls=new AtomicInteger();
        try{
            var futures=new ArrayList<Future<Map<String,Object>>>();
            for(int i=0;i<24;i++)futures.add(pool.submit(()->{start.await();return reads.get(key("000660"),()->{
                calls.incrementAndGet();try{release.await(3,TimeUnit.SECONDS);}catch(InterruptedException ex){throw new IllegalStateException(ex);}
                return Map.of("code","000660");});}));
            start.countDown();long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
            while(reads.counters().get("joined")<23 && System.nanoTime()<until)Thread.sleep(2);
            release.countDown();for(var f:futures)assertThat(f.get(3,TimeUnit.SECONDS)).containsEntry("code","000660");
            assertThat(calls).hasValue(1);assertThat(reads.counters().get("joined")).isEqualTo(23);
            assertThat(reads.get(key("005930"),()->Map.of("code","005930"))).containsEntry("code","005930");
            assertThat(reads.get(key("000660"),()->{throw new AssertionError();})).containsEntry("code","000660");
        }finally{release.countDown();pool.shutdownNow();}
    }
    @org.junit.jupiter.api.Test void weekendPageBoundUsesPreviousSyntheticTradingDay() {
        var friday=java.time.LocalDate.of(2026,12,4);
        for (int offset=0;offset<=2;offset++)
            assertThat(CatalogWireServer.lastFixtureTradingDay(friday.plusDays(offset))).isEqualTo(friday);
    }
}
