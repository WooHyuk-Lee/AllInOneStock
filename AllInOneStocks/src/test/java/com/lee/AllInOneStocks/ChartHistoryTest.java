package com.lee.AllInOneStocks;
import com.lee.AllInOneStocks.service.*;
import com.lee.AllInOneStocks.controller.ChartController;
import com.lee.AllInOneStocks.domain.stock.repository.StockRepository;
import org.junit.jupiter.api.Test;
import java.time.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import com.fasterxml.jackson.databind.ObjectMapper;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChartHistoryTest {
    long start=Instant.parse("2026-11-21T00:00:00Z").toEpochMilli();
    DemoChartHistory h=new DemoChartHistory();
    @Test void priceRuleMatchesExistingTradingScenario(){
        for(int i=0;i<500;i++) {
            assertThat(DemoChartHistory.price("D00001",i,"STEP")).isEqualTo(100000+(i%5)*100);
            assertThat(DemoChartHistory.price("D00002",i,"STEP")).isEqualTo(50000+(i%5)*100);
            assertThat(DemoChartHistory.price("D00001",i,"STATIC")).isEqualTo(100000);
        }
    }
    @Test void nominalPrestartIs120BarsAndNotMarketHistory(){
        h.record("D00001",start,0,1000,"STEP");var rows=h.snapshot("D00001",120);
        assertThat(rows).hasSize(120);assertThat(rows.get(0).provenance()).isEqualTo("SIMULATED");
        assertThat(rows.get(119).provenance()).isEqualTo("RECORDED");
        assertThat(rows.get(118).high()).isEqualTo(100400);assertThat(rows.get(118).low()).isEqualTo(100000);
        assertThat(rows.get(119).open()).isEqualTo(100000);
    }
    @Test void currentMinuteOhlcAndNextBoundary(){
        for(int i=0;i<61;i++)h.record("D00001",start+i*1000,i,1000,"STEP");
        var rows=h.snapshot("D00001",2);var first=rows.get(0);
        assertThat(first.open()).isEqualTo(100000);assertThat(first.high()).isEqualTo(100400);
        assertThat(first.low()).isEqualTo(100000);assertThat(first.close()).isEqualTo(100400);
        assertThat(rows.get(1).time()).isEqualTo(start+60000);assertThat(rows.get(1).open()).isEqualTo(100000);
    }
    @Test void duplicateAndReverseDoNotOverwrite(){
        h.record("D00001",start,0,1000,"STEP");h.record("D00001",start+1000,1,1000,"STEP");
        var before=h.snapshot("D00001",120);h.record("D00001",start+1000,1,1000,"STEP");h.record("D00001",start,0,1000,"STEP");
        assertThat(h.snapshot("D00001",120)).isEqualTo(before);
    }
    @Test void missingRuntimeMinutesAreNotFabricated(){
        h.record("D00001",start,0,1000,"STEP");h.record("D00001",start+180000,1,1000,"STEP");
        assertThat(h.snapshot("D00001",120)).noneMatch(b->b.time()==start+60000||b.time()==start+120000);
    }
    @Test void symbolIsolationAndStaticSinglePrice(){
        h.record("D00001",start,4,1000,"STEP");h.record("D00002",start,4,1000,"STATIC");
        assertThat(h.snapshot("D00002",120)).allMatch(b->b.open()==50000&&b.high()==50000&&b.low()==50000&&b.close()==50000);
        assertThat(h.snapshot("D00001",1).get(0).close()).isEqualTo(100400);
    }
    @Test void partialStartupMinuteClearlyMixed(){
        h.record("D00001",start+30000,0,1000,"STEP");
        var b=h.snapshot("D00001",1).get(0);assertThat(b.provenance()).isEqualTo("MIXED");
        assertThat(b.lastSourceTime()).isEqualTo(start+30000);assertThat(b.close()).isEqualTo(100000);
    }
    @Test void invalidInputAndLimits(){
        assertThatThrownBy(()->h.record("005930",start,0,1000,"STEP")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->h.record("D00001",start,0,0,"STEP")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->h.snapshot("D00001",121)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->h.snapshot("D00001",0)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void emptyStartupAndLiveUnsupportedNeverInventPrices(){
        var m=mock(MarketDataService.class);var s=mock(StockRepository.class);var c=new ChartController(h,m,s);
        when(m.mode()).thenReturn("DEMO");when(m.feedGeneration()).thenReturn("test");
        assertThat(c.chart("D00001","1m",120,"DEMO").get("status")).isEqualTo("EMPTY");
        when(m.mode()).thenReturn("LIVE");when(s.existsById("005930")).thenReturn(true);
        assertThat(c.chart("005930","1m",120,"LIVE").get("status")).isEqualTo("UNSUPPORTED");
        verify(m,never()).price(anyString());
    }
    @Test void controllerRejectsWrongModeSymbolIntervalLimit(){
        var m=mock(MarketDataService.class);var s=mock(StockRepository.class);var c=new ChartController(h,m,s);
        when(m.mode()).thenReturn("DEMO");
        assertThatThrownBy(()->c.chart("D00001","1m",120,"LIVE")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->c.chart("005930","1m",120,"DEMO")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->c.chart("D00001","1h",120,"DEMO")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->c.chart("D00001","1m",121,"DEMO")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void concurrentBoundaryReadAndRecordReturnWholeWindows() throws Exception {
        var fixed = Clock.fixed(Instant.ofEpochMilli(start + 314), ZoneOffset.UTC);
        for (int trial = 0; trial < 16; trial++) {
            var history = new DemoChartHistory();
            history.record("D00001", start - 1000, 0, 1000, "STEP");
            var barrier = new java.util.concurrent.CyclicBarrier(2);
            var writer = java.util.concurrent.Executors.newSingleThreadExecutor();
            try {
                var recorded = writer.submit(() -> {
                    barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
                    history.record("D00001", start + 300, 1, 1000, "STEP");
                    return true;
                });
                barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
                var window = history.minuteWindow("D00001", 120, fixed);
                var bars = window.bars();
                assertThat(window.asOf()).isEqualTo(start + 314);
                long latestTick = bars.get(bars.size() - 1).lastSourceTime();
                assertThat(latestTick).isIn(start - 1000, start + 300);
                assertThat(bars).hasSize(latestTick < start ? 119 : 120);
                for (int i = 0; i < bars.size(); i++)
                    assertThat(bars.get(i).time()).isEqualTo(start + (i - 119L) * 60000);
                assertThat(recorded.get(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                assertThat(history.minuteWindow("D00001", 2, fixed).bars())
                        .extracting(DemoChartHistory.Candle::time).containsExactly(start - 60000, start);
            } finally {
                writer.shutdownNow();
            }
        }
    }

    private final Clock clock = mock(Clock.class);

    private ChartController controller() {
        var market = mock(MarketDataService.class);
        when(market.mode()).thenReturn("DEMO");
        when(market.feedGeneration()).thenReturn("fixture");
        return new ChartController(h, market, mock(StockRepository.class), clock);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-11-28T15:00:00Z", "2026-11-29T00:00:00Z"})
    void defaultMinuteWindowAcrossMidnight(String instant) throws Exception {
        long boundary = Instant.parse(instant).toEpochMilli();
        var mvc = MockMvcBuilders.standaloneSetup(controller()).build();
        h.record("D00001", boundary - 1000, 0, 1000, "STEP");
        for (long offset : new long[]{-1, 0, 314, 6000, 120314}) {
            when(clock.millis()).thenReturn(boundary + offset);
            var response = mvc.perform(get("/api/market/chart").param("code", "D00001"))
                    .andReturn().getResponse();
            assertThat(response.getStatus()).isEqualTo(200);
            var json = new ObjectMapper().readTree(response.getContentAsByteArray());
            var bars = json.get("bars");
            long first = boundary + Math.floorDiv(offset, 60000) * 60000 - 119 * 60000;
            int expected = (int)((boundary - first) / 60000);
            assertThat(json.get("interval").asText()).isEqualTo("1m");
            assertThat(json.get("asOf").asLong()).isEqualTo(boundary + offset);
            assertThat(bars.size()).isEqualTo(expected);
            assertThat(bars.get(expected - 1).get("complete").asBoolean()).isEqualTo(offset >= 0);
            for (int i = 0; i < expected; i++)
                assertThat(bars.get(i).get("time").asLong()).isEqualTo(first + i * 60000L);
            System.out.printf("minute-window now=%d interval=1m count=%d first=%d last=%d%n",
                    boundary + offset, expected, first, bars.get(expected - 1).get("time").asLong());
        }
        when(clock.millis()).thenReturn(boundary + 314);
        h.record("D00001", boundary + 300, 1, 1000, "STEP");
        var response = mvc.perform(get("/api/market/chart").param("code", "D00001")).andReturn().getResponse();
        var bars = new ObjectMapper().readTree(response.getContentAsByteArray()).get("bars");
        assertThat(bars.size()).isEqualTo(120);
        assertThat(bars.get(119).get("time").asLong()).isEqualTo(boundary);
        System.out.printf("minute-window afterTick count=%d first=%d last=%d%n",
                bars.size(), bars.get(0).get("time").asLong(), bars.get(119).get("time").asLong());
    }
}
