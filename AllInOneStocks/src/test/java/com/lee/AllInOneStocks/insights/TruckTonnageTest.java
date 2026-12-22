package com.lee.AllInOneStocks.insights;

import java.math.BigDecimal;
import java.net.URI;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.lee.AllInOneStocks.insights.InsightModels.*;

class TruckTonnageTest {
    private final InsightTest.Time clock = new InsightTest.Time();
    private final AtomicInteger trucks = new AtomicInteger(), rates = new AtomicInteger(), freight = new AtomicInteger();
    private volatile String error;
    private volatile String body = """
        {"observations":[{"date":"2026-10-01","value":"114.5"},{"date":"2026-09-01","value":"111.5"},
          {"date":"2026-08-01","value":"."},{"date":"2026-09-01","value":"111.50"},
          {"date":"2025-10-01","value":"108.5"}]}
        """;
    private final InsightHttp http = new InsightHttp() {
        @Override public String get(URI uri, Map<String,String> headers) {
            if (uri.getHost().equals("data.bts.gov")) {
                freight.incrementAndGet();
                return """
                    [{"obs_date":"2026-10-01","tsi_freight":"132.3"}]
                    """;
            }
            if (uri.getHost().equals("api.bls.gov")) throw new Failure("PROVIDER_ERROR");
            assertEquals("api.stlouisfed.org",uri.getHost());
            assertEquals("/fred/series/observations",uri.getPath());
            if (uri.getQuery().startsWith("series_id=TRUCKD11&")) {
                trucks.incrementAndGet();
                assertTrue(uri.getQuery().contains("sort_order=desc&limit=37&api_key="));
                if (error != null) throw new Failure(error);
                return body;
            }
            assertTrue(uri.getQuery().contains("limit=800&"));
            rates.incrementAndGet();
            return """
                {"observations":[{"date":"2026-11-22","value":"3.5"}]}
                """;
        }
    };
    private final InsightService service = new InsightService(new InsightProviders(http,true,true,"fixture",false,"",""),clock);
    @AfterEach void close() { service.close(); }

    private Series fetch(String group, String id) throws Exception {
        for (int n=0;n<200;n++) {
            var s=service.indicators(group,"US",24).stream().filter(v->id.equals(v.indicatorId())).findFirst().orElseThrow();
            if (!"REFRESHING".equals(s.reason())) return s;
            Thread.sleep(5);
        }
        throw new AssertionError("refresh did not finish");
    }
    private Series truck() throws Exception { return fetch("risk","us-trucking"); }

    @Test void independentMonthlyHistoryAndComparisons() throws Exception {
        var s=truck();
        assertEquals(Status.OK,s.status());
        assertEquals("FRED",s.provider());
        assertEquals("TRUCKD11",s.seriesId());
        assertEquals("MONTHLY",s.frequency());
        assertEquals("지수 (2015=100)",s.unit());
        assertEquals("2026-10",s.period());
        assertEquals(new BigDecimal("114.5"),s.value());
        assertEquals(new BigDecimal("3.0"),s.change());
        assertEquals(new BigDecimal("6.0"),s.yearAgoChange());
        assertNull(s.releasedAt());
        assertEquals(List.of("2025-10","2026-09","2026-10"),s.history().stream().map(Point::period).toList());
        var other=fetch("risk","us-freight");
        assertEquals("BTS",other.provider());
        assertEquals(new BigDecimal("132.3"),other.value());
        assertEquals("지수 (2000=100)",other.unit());
        assertEquals(0,rates.get());
        assertEquals(1,trucks.get());
    }
    @Test void disabledNeverRequestsOrInventsData() {
        var disabled=new InsightService(new InsightProviders(http,false,true,"",false,"",""),clock);
        try {
            var s=disabled.indicators("risk","US",12).stream().filter(v->"us-trucking".equals(v.indicatorId())).findFirst().orElseThrow();
            assertEquals(Status.NOT_CONFIGURED,s.status());
            assertTrue(s.history().isEmpty());
            assertNull(s.value());
            assertEquals(0,trucks.get());
        } finally {disabled.close();}
    }
    @Test void ratePairUsesDailySlotAndTruckFailureDoesNotPoisonIt() throws Exception {
        assertEquals("DAILY",fetch("macro","us-rate-lower").frequency());
        assertEquals(0,trucks.get());
        error="RATE_LIMITED";
        assertEquals(Status.UNAVAILABLE,truck().status());
        assertEquals("RATE_LIMITED",truck().reason());
        assertEquals(Status.OK,fetch("risk","us-freight").status());
        assertEquals(Status.OK,fetch("macro","us-rate-upper").status());
        assertEquals(2,rates.get());
        assertEquals(1,trucks.get());
    }
    @Test void missingValueCannotBecomeZero() throws Exception {
        body="""
            {"observations":[{"date":"2026-10-01","value":"."}]}
            """;
        assertEquals(Status.UNAVAILABLE,truck().status());
        assertNull(truck().value());
        assertEquals("NO_DATA",truck().reason());
    }
    @Test void conflictingMonthsRejected() {
        assertEquals("CONFLICTING_OBSERVATIONS",assertThrows(InsightHttp.Failure.class,
            ()->InsightParsers.truckTonnage(body.replace("111.50","111.80"))).reason);
    }
    @Test void invalidFrequencyAndNegativeValuesRejected() {
        assertThrows(InsightHttp.Failure.class,()->InsightParsers.truckTonnage(body.replace("10-01","10-15")));
        assertThrows(InsightHttp.Failure.class,()->InsightParsers.truckTonnage(body.replace("114.5","-1")));
    }
    @Test void cacheExpiresAndRetainsLastGoodSnapshotThroughFailure() throws Exception {
        var first=truck();
        clock.hours(11);
        assertEquals(first.fetchedAt(),truck().fetchedAt());
        assertEquals(1,trucks.get());
        error="TIMEOUT";
        clock.hours(1);
        var stale=truck();
        assertEquals(Status.STALE,stale.status());
        assertEquals(first.fetchedAt(),stale.fetchedAt());
        assertEquals(first.history(),stale.history());
        assertEquals(2,trucks.get());
        error=null;
        clock.hours(1);
        assertEquals(Status.OK,truck().status());
        assertEquals(3,trucks.get());
    }
}
