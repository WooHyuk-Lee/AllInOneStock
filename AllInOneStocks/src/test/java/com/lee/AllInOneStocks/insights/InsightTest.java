package com.lee.AllInOneStocks.insights;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import java.util.*;
import java.time.*;
import java.math.*;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.lee.AllInOneStocks.insights.InsightModels.*;

class InsightTest {
    String bls(String data){return "{\"status\":\"REQUEST_SUCCEEDED\",\"Results\":{\"series\":[{\"seriesID\":\"LNS14000000\",\"data\":["+data+"]}]}}";}
    String row(String period,String value){return "{\"year\":\"2026\",\"period\":\""+period+"\",\"value\":\""+value+"\",\"footnotes\":[{\"code\":\"P\"}]}";}
    Point point(String period,String value){return new Point(period,new BigDecimal(value),false);}
    Map<String,List<Point>> data(String v){return Map.of("test",List.of(point("2026-10",v)));}
    static class Time extends Clock {
        Instant now=Instant.parse("2026-11-23T00:00:00Z");
        public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId z){return this;}public Instant instant(){return now;}
        void hours(int n){now=now.plusSeconds(n*3600L);}
    }
    @Test void blsSortDedupAndPreliminary(){var a=InsightParsers.bls(bls(row("M10","4.1")+","+row("M09","4.0")+","+row("M10","4.1")),"LNS14000000");assertEquals(2,a.size());assertEquals("2026-09",a.get(0).period());assertTrue(a.get(1).preliminary());}
    @Test void missingAndAnnualAverageExcluded(){assertEquals(0,InsightParsers.bls(bls(row("M13","4")+","+row("M10","-")),"LNS14000000").size());}
    @Test void conflictingDuplicateRejected(){assertThrows(InsightHttp.Failure.class,()->InsightParsers.bls(bls(row("M10","4")+","+row("M10","5")),"LNS14000000"));}
    @Test void wrongSeriesRejected(){assertThrows(InsightHttp.Failure.class,()->InsightParsers.bls(bls(row("M10","4")),"wrong"));}
    @Test void revisionsReplaceSnapshot(){Time c=new Time();InsightCache cache=new InsightCache(c,Runnable::run);assertEquals(new BigDecimal("4.0"),cache.get(true,()->data("4.0")).data().get("test").get(0).value());c.hours(13);assertEquals(new BigDecimal("4.2"),cache.get(true,()->data("4.2")).data().get("test").get(0).value());}
    @Test void payrollIsMonthlyChangeInThousands(){var p=InsightParsers.monthlyChange(List.of(point("2026-07","150000"),point("2026-08","150123"),point("2026-10","150200")));assertEquals(1,p.size());assertEquals(new BigDecimal("123"),p.get(0).value());}
    @Test void payrollCanDecrease(){assertEquals(new BigDecimal("-2"),InsightParsers.monthlyChange(List.of(point("2026-09","10"),point("2026-10","8"))).get(0).value());}
    @Test void btsDatesValues(){var p=InsightParsers.bts("[{\"obs_date\":\"2026-09-01T00:00:00.000\",\"tsi_freight\":\"130.2\"}]");assertEquals(point("2026-09","130.2"),p.get(0));}
    @Test void btsInvalidDate(){assertThrows(InsightHttp.Failure.class,()->InsightParsers.bts("[{\"obs_date\":\"bad-date-value\",\"tsi_freight\":\"130\"}]"));}
    @Test void fredMissingSorted(){var p=InsightParsers.fred("{\"observations\":[{\"date\":\"2026-10-02\",\"value\":\"4.25\"},{\"date\":\"2026-10-01\",\"value\":\".\"}]}");assertEquals(1,p.size());}
    @Test void targetRangeSameDayAndOrder(){assertTrue(InsightParsers.validRange(point("2026-10-01","3"),point("2026-10-01","4")));assertFalse(InsightParsers.validRange(point("2026-10-02","3"),point("2026-10-01","4")));assertFalse(InsightParsers.validRange(point("2026-10-01","5"),point("2026-10-01","4")));}
    @Test void buffettSameUsdBillionNoQuarterMultiplication(){assertEquals(new BigDecimal("200.0000"),InsightParsers.buffett(new BigDecimal("60000"),new BigDecimal("30000"),"2026Q2","2026Q2"));}
    @Test void buffettInvalidDenominatorAndPeriod(){assertThrows(IllegalArgumentException.class,()->InsightParsers.buffett(BigDecimal.ONE,BigDecimal.ZERO,"2026Q2","2026Q2"));assertThrows(IllegalArgumentException.class,()->InsightParsers.buffett(BigDecimal.ONE,BigDecimal.ONE,"2026Q1","2026Q2"));}
    @ParameterizedTest @ValueSource(strings={"javascript:alert(1)","data:text/html,evil","http://127.0.0.1/x","https://user:pass@example.com/","//example.com","https://local.internal/x","http://[::1]/","https://example.com:8080/x"})
    void dangerousLinksRejected(String url){assertNull(InsightParsers.safeLink(url));}
    @Test void textSanitizer(){assertEquals("경제 & 시장",InsightParsers.text("<script>alert(1)</script><b>경제</b> &amp; 시장"));}
    @Test void safePublicLink(){assertEquals("https://example.com/news",InsightParsers.safeLink("https://example.com/news"));}
    @Test void newsTimeAndNoInventedPublisher(){var p=InsightParsers.naver("{\"items\":[{\"title\":\"<b>FIXTURE</b> 뉴스\",\"originallink\":\"https://example.com/news\",\"pubDate\":\"Mon, 23 Nov 2026 09:00:00 +0900\"}]}");assertEquals(Instant.parse("2026-11-23T00:00:00Z"),p.get(0).publishedAt());assertNull(p.get(0).publisher());assertEquals("FIXTURE 뉴스",p.get(0).title());}
    @Test void newsUnsafeResponseRejectedAsWhole(){assertThrows(InsightHttp.Failure.class,()->InsightParsers.naver("{\"items\":[{\"title\":\"x\",\"originallink\":\"javascript:evil\"}]}"));}
    @ParameterizedTest @ValueSource(strings={"{broken","<html>error</html>",""}) void malformedJson(String s){assertThrows(InsightHttp.Failure.class,()->InsightParsers.json(s));}
    @Test void cacheHitExpiryAndStaleFailure(){Time c=new Time();InsightCache cache=new InsightCache(c,Runnable::run);AtomicInteger n=new AtomicInteger();var loader=(java.util.function.Supplier<Map<String,List<Point>>>)(()->{n.incrementAndGet();return data("1");});var first=cache.get(true,loader);assertEquals(Status.OK,first.status());cache.get(true,loader);assertEquals(1,n.get());c.hours(13);var stale=cache.get(true,()->{throw new InsightHttp.Failure("TIMEOUT");});assertEquals(Status.STALE,stale.status());assertEquals(first.fetchedAt(),stale.fetchedAt());cache.get(true,loader);assertEquals(1,n.get());c.hours(1);assertEquals(Status.OK,cache.get(true,loader).status());assertEquals(2,n.get());}
    @Test void cacheSingleFlight(){Time c=new Time();List<Runnable> jobs=new ArrayList<>();InsightCache cache=new InsightCache(c,jobs::add);for(int i=0;i<20;i++)assertEquals("REFRESHING",cache.get(true,()->data("1")).reason());assertEquals(1,jobs.size());jobs.get(0).run();assertEquals(Status.OK,cache.get(true,()->data("2")).status());}
    @Test void providerBudgetAndBackoff(){Time c=new Time();InsightCache cache=new InsightCache(c,Runnable::run);AtomicInteger n=new AtomicInteger();for(int i=0;i<5;i++){cache.get(true,()->{n.incrementAndGet();throw new InsightHttp.Failure("RATE_LIMITED");});c.hours(4);}assertEquals(4,n.get());}
    @Test void disabledNeverCalls(){InsightCache c=new InsightCache(new Time(),Runnable::run);assertEquals(Status.NOT_CONFIGURED,c.get(false,()->{fail();return null;}).status());}
    @Test void noConfigAndGoogleNeverUseHttp(){InsightHttp h=mock(InsightHttp.class);var p=new InsightProviders(h,false,false,"",false,"","");assertEquals(Status.NOT_CONFIGURED,p.news("NAVER","KR","ECONOMY",Instant.now()).status());assertEquals(Status.UNSUPPORTED,p.news("GOOGLE","GLOBAL","ECONOMY",Instant.now()).status());verifyNoInteractions(h);}
    @ParameterizedTest @CsvSource({"401,AUTH_FAILED","403,AUTH_FAILED","429,RATE_LIMITED","503,PROVIDER_ERROR","302,HTTP_ERROR"})
    void httpErrorsSanitized(int code,String reason)throws Exception{HttpURLConnection conn=mock(HttpURLConnection.class);when(conn.getResponseCode()).thenReturn(code);InsightHttp h=new InsightHttp(){protected HttpURLConnection open(URI uri){return conn;}};assertEquals(reason,assertThrows(InsightHttp.Failure.class,()->h.get(URI.create("https://api.bls.gov/x"),Map.of())).reason);verify(conn).setInstanceFollowRedirects(false);}
    @Test void timeoutAndSizeBound()throws Exception{InsightHttp h=new InsightHttp(){protected HttpURLConnection open(URI uri)throws IOException{throw new SocketTimeoutException("secret must not escape");}};assertEquals("TIMEOUT",assertThrows(InsightHttp.Failure.class,()->h.get(URI.create("https://api.bls.gov/x"),Map.of())).getMessage());assertThrows(InsightHttp.Failure.class,()->InsightHttp.bounded(new ByteArrayInputStream(new byte[262145])));}
    @ParameterizedTest @ValueSource(strings={"http://api.bls.gov/x","https://localhost/x","https://api.bls.gov@evil.test/x","https://api.bls.gov:8443/x"})void ssrfDenied(String url){assertThrows(InsightHttp.Failure.class,()->InsightHttp.validate(URI.create(url)));}
    @Test void oldObservationNotLatestEvenFreshCache(){var d=new InsightService.Definition("x","X","US","%","BLS","id","https://bls.gov","","macro",null,"");var now=Instant.parse("2026-11-23T00:00:00Z");var s=new InsightCache.Snapshot(Map.of("x",List.of(point("2024-01","4"))),now,now,Status.OK,"");assertEquals(Status.STALE,InsightService.normalize(d,s,12,now).status());}
    @Test void noFutureAndNoFabricatedReleaseTime(){var d=new InsightService.Definition("x","X","US","%","BLS","id","https://bls.gov","","macro",null,"");var now=Instant.parse("2026-11-23T00:00:00Z");var s=new InsightCache.Snapshot(Map.of("x",List.of(point("2026-10","4"),point("2027-01","9"))),now,now,Status.OK,"");var v=InsightService.normalize(d,s,12,now);assertEquals("2026-10",v.period());assertNull(v.releasedAt());assertNull(v.previous());}
}
