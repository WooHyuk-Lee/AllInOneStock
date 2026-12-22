package com.lee.AllInOneStocks;

import com.lee.AllInOneStocks.service.*;
import com.lee.AllInOneStocks.controller.ChartController;
import com.lee.AllInOneStocks.domain.stock.repository.StockRepository;
import org.junit.jupiter.api.Test;
import java.time.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChartIndicatorsTest {
    long monday = Instant.parse("2026-11-23T00:00:00Z").toEpochMilli();
    DemoChartHistory h = new DemoChartHistory();
    void tick(long t,long i){h.record("D00001",t,i,1000,"STEP");}
    @Test void enoughWarmupAndVirtualWeekdaysOnly(){
        tick(monday,0);var bars=h.dailySnapshot("D00001",240,monday);
        assertThat(bars).hasSize(240).allMatch(b->DemoChartHistory.virtualTradingDay(b.time()));
        assertThat(bars.subList(0,239)).allMatch(b->b.complete()&&b.provenance().equals("SIMULATED"));
        assertThat(bars.get(239).complete()).isFalse();
    }
    @Test void seoulBoundaryIsNotUtcMidnight(){
        long before=Instant.parse("2026-11-23T14:59:59Z").toEpochMilli();
        tick(before,0);tick(before+1000,1);
        var b=h.dailySnapshot("D00001",2,before+1000);
        assertThat(b.get(0).time()).isEqualTo(Instant.parse("2026-11-22T15:00:00Z").toEpochMilli());
        assertThat(b.get(1).time()-b.get(0).time()).isEqualTo(86400000);
        assertThat(b.get(0).complete()).isTrue();assertThat(b.get(1).complete()).isFalse();
    }
    @Test void weekendHasNoInventedCurrentDailyBar(){
        long sunday=Instant.parse("2026-11-22T01:00:00Z").toEpochMilli();
        tick(sunday,0);var rows=h.dailySnapshot("D00001",240,sunday);
        assertThat(rows).hasSize(239).allMatch(DemoChartHistory.Candle::complete);
        assertThat(rows).noneMatch(b->b.time()==DemoChartHistory.day(sunday));
        assertThat(h.snapshot("D00001",120)).hasSize(120);
    }
    @Test void actualAcceptedDailyOhlcUsesUnchangedTradingScenario(){
        for(int i=0;i<5;i++)tick(monday+i*1000,i);
        var b=h.dailySnapshot("D00001",1,monday+5000).get(0);
        assertThat(b.open()).isEqualTo(100000);assertThat(b.high()).isEqualTo(100400);
        assertThat(b.low()).isEqualTo(100000);assertThat(b.close()).isEqualTo(100400);
        assertThat(b.provenance()).isEqualTo("RECORDED");assertThat(b.volumeProvenance()).isEqualTo("SIMULATED");
    }
    @Test void intervalVolumeIsPositiveDeterministicNotTickCounter(){
        tick(monday,0);tick(monday+1000,1);
        var b=h.snapshot("D00001",1).get(0);
        assertThat(b.volume()).isEqualTo(DemoChartHistory.simulatedVolume("D00001",b.time(),b.lastSourceTime())).isPositive();
        var other=new DemoChartHistory();other.record("D00001",monday,0,1000,"STEP");other.record("D00001",monday+1000,1,1000,"STEP");
        assertThat(other.snapshot("D00001",120)).isEqualTo(h.snapshot("D00001",120));
    }
    @Test void dailyDuplicatesAndReversalsDoNotDoubleCount(){
        tick(monday,0);tick(monday+1000,1);var before=h.dailySnapshot("D00001",240,monday+2000);
        tick(monday+1000,1);tick(monday,0);
        assertThat(h.dailySnapshot("D00001",240,monday+2000)).isEqualTo(before);
    }
    @Test void runtimeMissingWeekdaysNotFilled(){
        tick(monday,0);tick(monday+3*86400000L,1);
        var rows=h.dailySnapshot("D00001",240,monday+3*86400000L);
        assertThat(rows).noneMatch(b->b.time()==DemoChartHistory.day(monday)+86400000||b.time()==DemoChartHistory.day(monday)+2*86400000L);
    }
    @Test void staticAndSymbolIsolation(){
        tick(monday,0);h.record("D00002",monday,0,1000,"STATIC");
        assertThat(h.dailySnapshot("D00002",240,monday)).allMatch(b->b.open()==50000&&b.close()==50000&&b.high()==50000&&b.low()==50000);
        assertThat(h.dailySnapshot("D00001",240,monday)).allMatch(b->b.low()>=100000);
    }
    @Test void limitsAndNoData(){
        assertThat(h.dailySnapshot("D00001",240,monday)).isEmpty();
        assertThatThrownBy(()->h.dailySnapshot("D00001",241,monday)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->h.dailySnapshot("D00001",0,monday)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void calendarLookbackBoundDoesNotReturnFutureOrAncientBars(){
        tick(monday,0);
        assertThat(h.dailySnapshot("D00001",240,monday-86400000)).allMatch(b->b.time()<=DemoChartHistory.day(monday-86400000));
        assertThat(h.dailySnapshot("D00001",240,monday+401L*86400000)).isEmpty();
    }
    @Test void controllerDailyExtensionDoesNotReadTradingPrice(){
        var m=mock(MarketDataService.class);var s=mock(StockRepository.class);var c=new ChartController(h,m,s);
        when(m.mode()).thenReturn("DEMO");when(m.feedGeneration()).thenReturn("test");tick(monday,0);
        assertThat(c.chart("D00001","1d",240,"DEMO").get("interval")).isEqualTo("1d");
        assertThat(c.chart("D00001","1d",240,"DEMO").get("volumeSemantics")).isEqualTo("SIMULATED_INTERVAL_TOTAL");
        assertThatThrownBy(()->c.chart("D00001","1d",241,"DEMO")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->c.chart("D00001","1m",121,"DEMO")).isInstanceOf(IllegalArgumentException.class);
        verify(m,never()).price(anyString());
        when(m.mode()).thenReturn("LIVE");when(s.existsById("005930")).thenReturn(true);
        assertThat(c.chart("005930","1d",240,"LIVE").get("status")).isEqualTo("UNSUPPORTED");
        assertThat(c.chart("005930","1d",240,"LIVE").get("adjustment")).isEqualTo("UNSPECIFIED");
    }
}
