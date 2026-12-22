package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;

class MarketInformationTest {
    final ObjectMapper json=new ObjectMapper();
    ObjectNode holding(String numerator,String denominator) {
        return json.createObjectNode().put("stck_shrn_iscd","005930").put("frgn_hldn_qty",numerator)
                .put("lstn_stcn",denominator).put("frgn_ntby_qty","999").put("hts_frgn_ehrt","20");
    }
    @Test void percentageUsesOnlySameSymbolQuantitiesAndPreservesUnknownDate() {
        var h=MarketInformation.holding(holding("1","3"),"005930",123);
        assertThat(h.percent()).isEqualByComparingTo("33.33");
        assertThat(h.observedAt()).isEqualTo(123);assertThat(h.basisDate()).isNull();
        assertThat(MarketInformation.holding(holding("0","10"),"005930",123).percent()).isEqualByComparingTo("0");
        assertThat(MarketInformation.holding(holding("1","3"),"000660",123).percent()).isNull();
        assertThat(MarketInformation.holding(json.createObjectNode(),"005930",123).percent()).isNull();
    }
    @ParameterizedTest @CsvSource({"'','1'","2,0","-1,1","2,1","1,2.5","garbled,2"})
    void invalidHoldingNeverDefaultsToZero(String n,String d) {
        assertThat(MarketInformation.holding(holding(n,d),"005930",0).percent()).isNull();
    }
    ObjectNode index() {
        return json.createObjectNode().put("bstp_cls_code","0013").put("bstp_nmix_prpr","1234.5678")
                .put("bstp_nmix_prdy_vrss","2.015").put("bstp_nmix_prdy_ctrt","0.001").put("prdy_vrss_sign","5");
    }
    @Test void sectorsUseProviderChangesWithTheirOwnCodesAndPrecision() {
        var rows=MarketInformation.sectors(json.createArrayNode().add(index()));
        assertThat(rows).hasSize(5);assertThat(rows.get(0).points()).isEqualByComparingTo("1234.5678");
        assertThat(rows.get(0).rate()).isEqualByComparingTo("-0.001");
        assertThat(rows.get(0).change()).isEqualByComparingTo("-2.015");
        assertThat(rows.get(1).rate()).isNull();
        assertThatThrownBy(()->MarketInformation.sectors(json.createArrayNode().add(index()).add(index()))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->MarketInformation.index(index(),"1001","코스닥")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void extraOperationNeedsSeparateBudgetAndRealHost() {
        var config=new KisReadOnlyConfig();config.enabled=true;config.multiSymbol=true;config.reviewSymbols="005930";
        config.key="fake";config.secret="fake";config.budget=2;
        var count=new AtomicInteger();
        var transport=new KisTransport(config,json,(u,m,h,b)->{
            count.incrementAndGet();return new KisTransport.Reply(200,"{\"rt_cd\":\"0\"}".getBytes());
        },Clock.fixed(java.time.Instant.parse("2026-12-04T03:00:00Z"),java.time.ZoneOffset.UTC));
        var query=Map.of("FID_INPUT_ISCD","0001","FID_COND_MRKT_DIV_CODE","U");
        assertThatThrownBy(()->transport.call(KisTransport.Operation.INDEX,query,Map.of(),"token")).hasMessage("INFORMATION_OFF");
        config.informationBudget=1;
        assertThatThrownBy(()->transport.call(KisTransport.Operation.INDEX,Map.of("FID_INPUT_ISCD","005930"),Map.of(),"token")).hasMessage("QUERY_BOUNDARY");
        assertThatThrownBy(()->KisTransport.boundary("https://openapivts.koreainvestment.com:29443","GET",KisTransport.Operation.INDEX.path,KisTransport.Operation.INDEX.tr)).hasMessage("READ_ONLY_BOUNDARY");
        transport.call(KisTransport.Operation.INDEX,query,Map.of(),"token");
        assertThatThrownBy(()->transport.call(KisTransport.Operation.INDEX,query,Map.of(),"token")).hasMessage("INFORMATION_BUDGET");
        transport.call(KisTransport.Operation.PRICE,Map.of("FID_INPUT_ISCD","005930","FID_COND_MRKT_DIV_CODE","J"),Map.of(),"token");
        assertThat(count.get()).isEqualTo(2);
    }
    @Test void snapshotRunsBeforeQueuedInformationAndConcurrentReadersShareOneLoad() throws Exception {
        var reads=new MarketReads();var pool=Executors.newFixedThreadPool(8);
        var hold=new CountDownLatch(1);var entered=new CountDownLatch(1);
        var sequence=new CopyOnWriteArrayList<String>();
        var day=LocalDate.of(2026,12,4);
        try {
            pool.submit(()->reads.get(new MarketReads.Key("REAL","KRX","occupied",MarketReads.Kind.MINUTE,day),()->{
                entered.countDown();try {hold.await(5,TimeUnit.SECONDS);}catch(InterruptedException e){throw new AssertionError(e);}return Map.of();
            }));
            assertThat(entered.await(3,TimeUnit.SECONDS)).isTrue();
            var info=new MarketReads.Key("REAL","KRX","0001",MarketReads.Kind.INFORMATION,day);
            var jobs=new java.util.ArrayList<Future<?>>();
            for(int i=0;i<5;i++) jobs.add(pool.submit(()->reads.get(info,()->{sequence.add("info");return Map.of("value",1);})));
            jobs.add(pool.submit(()->reads.get(new MarketReads.Key("REAL","KRX","005930",MarketReads.Kind.SNAPSHOT,day),()->{sequence.add("snapshot");return Map.of();})));
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
            while((reads.counters().get("pending")<3 || reads.counters().get("joined")<4) && System.nanoTime()<until) Thread.sleep(2);
            assertThat(reads.counters().get("joined")).isEqualTo(4L);
            hold.countDown();for(var job:jobs)job.get(5,TimeUnit.SECONDS);
            assertThat(sequence).containsExactly("snapshot","info");
            assertThat(reads.get(info,()->{throw new AssertionError();})).containsEntry("value",1);
        } finally {hold.countDown();pool.shutdownNow();reads.close();}
    }
}
