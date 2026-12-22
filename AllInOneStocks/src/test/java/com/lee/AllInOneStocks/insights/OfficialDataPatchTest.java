package com.lee.AllInOneStocks.insights;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import java.net.URI;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static com.lee.AllInOneStocks.insights.InsightModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OfficialDataPatchTest {
    Point point(String day,String value){return new Point(day,new BigDecimal(value),false);}
    String fred(String day,String value){return "{\"observations\":[{\"date\":\""+day+"\",\"value\":\""+value+"\"}]}";}
    InsightProviders provider(InsightHttp http,boolean fred,boolean naver){return new InsightProviders(http,false,fred,"FIXTURE_FRED_KEY",naver,"FIXTURE_NCP_ID","FIXTURE_NCP_KEY");}
    String news(){return "{\"items\":[{\"title\":\"<b>FIXTURE</b> 기사\",\"originallink\":\"https://example.com/fixture\",\"pubDate\":\"Mon, 23 Nov 2026 09:00:00 +0900\"}]}";}
    String ecos(String code,String item,String unit,String date){return "{\"StatisticSearch\":{\"row\":[{\"STAT_CODE\":\""+code+"\",\"ITEM_CODE1\":\""+item+"\",\"UNIT_NAME\":\""+unit+"\",\"TIME\":\""+date+"\",\"DATA_VALUE\":\"2.5\"}]}}";}

    @Test void fredBothSeriesV1AndSameDate() {
        InsightHttp http=mock(InsightHttp.class);
        when(http.get(any(),anyMap())).thenAnswer(a->fred("2026-11-23",((URI)a.getArgument(0)).getQuery().contains("DFEDTARL")?"3.0":"3.25"));
        var result=provider(http,true,false).load("FRED");
        assertEquals(new BigDecimal("3.0"),result.get("us-rate-lower").get(0).value());
        assertEquals(new BigDecimal("3.25"),result.get("us-rate-upper").get(0).value());
        ArgumentCaptor<URI> urls=ArgumentCaptor.forClass(URI.class);verify(http,times(2)).get(urls.capture(),eq(Map.of()));
        assertTrue(urls.getAllValues().stream().allMatch(u->u.getHost().equals("api.stlouisfed.org")&&u.getPath().equals("/fred/series/observations")&&u.getQuery().contains("limit=800")));
    }
    @Test void fredDifferentLatestDayRejected(){assertThrows(InsightHttp.Failure.class,()->InsightParsers.validateFredRange(List.of(point("2026-11-22","3")),List.of(point("2026-11-23","4"))));}
    @Test void fredHistoricInversionRejected(){assertThrows(InsightHttp.Failure.class,()->InsightParsers.validateFredRange(List.of(point("2026-11-22","5"),point("2026-11-23","3")),List.of(point("2026-11-22","4"),point("2026-11-23","4"))));}
    @Test void fredGapsNotFilled(){var low=List.of(point("2026-11-21","3"),point("2026-11-23","3"));var high=List.of(point("2026-11-22","4"),point("2026-11-23","4"));assertDoesNotThrow(()->InsightParsers.validateFredRange(low,high));assertEquals(2,low.size());}
    @Test void fredMissingRangeRejected(){assertThrows(InsightHttp.Failure.class,()->InsightParsers.validateFredRange(List.of(),List.of(point("2026-11-23","4"))));}
    @Test void fredNegativeRateStillValidWhenOrdered(){assertDoesNotThrow(()->InsightParsers.validateFredRange(List.of(point("2026-11-23","-1")),List.of(point("2026-11-23","0"))));}
    @Test void fredMissingValuesRemainMissing(){assertTrue(InsightParsers.fred("{\"observations\":[{\"date\":\"2026-11-23\",\"value\":\".\"},{\"date\":\"2026-11-22\",\"value\":\"\"}]}").isEmpty());}
    @Test void naverHubHeadersEndpointAndFixedQuery(){
        InsightHttp http=mock(InsightHttp.class);when(http.get(any(),anyMap())).thenReturn(news());
        var result=provider(http,false,true).news("NAVER","GLOBAL","RATES",Instant.EPOCH);
        ArgumentCaptor<URI> url=ArgumentCaptor.forClass(URI.class);
        verify(http).get(url.capture(),eq(Map.of("X-NCP-APIGW-API-KEY-ID","FIXTURE_NCP_ID","X-NCP-APIGW-API-KEY","FIXTURE_NCP_KEY")));
        assertEquals("naverapihub.apigw.ntruss.com",url.getValue().getHost());assertEquals("/search/v1/news",url.getValue().getPath());
        assertTrue(url.getValue().getQuery().contains("display=10&start=1&sort=date&format=json"));
        assertEquals("FIXTURE 기사",result.items().get(0).title());assertNull(result.items().get(0).publisher());
        assertEquals(Instant.parse("2026-11-23T00:00:00Z"),result.items().get(0).publishedAt());
    }
    @Test void naverInvalidDateRejected(){assertThrows(InsightHttp.Failure.class,()->InsightParsers.naver(news().replace("Mon, 23 Nov 2026 09:00:00 +0900","not-a-date")));}
    @Test void naverEmptyResultsAllowed(){assertTrue(InsightParsers.naver("{\"items\":[]}").isEmpty());}
    @Test void missingKeysNeverCall(){var h=mock(InsightHttp.class);var p=new InsightProviders(h,false,true,"",true,"","");assertFalse(p.enabled("FRED"));assertFalse(p.enabled("ECOS"));assertFalse(p.newsEnabled());assertEquals(Status.NOT_CONFIGURED,p.news("NAVER","KR","ECONOMY",Instant.EPOCH).status());verifyNoInteractions(h);}
    @Test void ecosLargerBodyStillBounded() throws Exception {
        assertEquals(300000,InsightHttp.bounded(new java.io.ByteArrayInputStream(new byte[300000]),524288).length());
        assertThrows(InsightHttp.Failure.class,()->InsightHttp.bounded(new java.io.ByteArrayInputStream(new byte[524289]),524288));
        assertThrows(InsightHttp.Failure.class,()->InsightHttp.bounded(new java.io.ByteArrayInputStream(new byte[300000])));
    }
    @Test void ecosOfficialDefinitionAndDate(){assertEquals(point("2026-11-23","2.5"),InsightParsers.ecos(ecos("722Y001","0101000","연%","20261123")).get(0));}
    @ParameterizedTest @ValueSource(strings={"wrong-table","wrong-item","wrong-unit","wrong-date"})
    void ecosDefinitionMismatchRejected(String kind){String body=ecos(kind.equals("wrong-table")?"817Y002":"722Y001",kind.equals("wrong-item")?"0102000":"0101000",kind.equals("wrong-unit")?"원":"연%",kind.equals("wrong-date")?"20261301":"20261123");assertThrows(InsightHttp.Failure.class,()->InsightParsers.ecos(body));}
    @Test void ecosAuthErrorSanitized(){var e=assertThrows(InsightHttp.Failure.class,()->InsightParsers.ecos("{\"RESULT\":{\"CODE\":\"INFO-100\",\"MESSAGE\":\"DO_NOT_ECHO\"}}"));assertEquals("AUTH_FAILED",e.getMessage());}
    @Test void ecosNoData(){assertEquals("NO_DATA",assertThrows(InsightHttp.Failure.class,()->InsightParsers.ecos("{\"RESULT\":{\"CODE\":\"INFO-200\"}}")).reason);}
    @Test void ecosBoundedOfficialRequest(){
        var h=mock(InsightHttp.class);when(h.get(any(),anyMap())).thenReturn(ecos("722Y001","0101000","연%","20261123"));var p=provider(h,false,false);
        ReflectionTestUtils.setField(p,"ecosEnabled",true);ReflectionTestUtils.setField(p,"ecosKey","fixtureecoskey");assertTrue(p.enabled("ECOS"));p.load("ECOS");
        ArgumentCaptor<URI> url=ArgumentCaptor.forClass(URI.class);verify(h).get(url.capture(),eq(Map.of()));
        assertEquals("ecos.bok.or.kr",url.getValue().getHost());assertTrue(url.getValue().getPath().contains("/json/kr/1/800/722Y001/D/"));assertTrue(url.getValue().getPath().endsWith("/0101000"));
    }
    @Test void removedKosisKeepsKrRateAndUsEmployment(){try(ServiceScope scope=new ServiceScope(provider(mock(InsightHttp.class),false,false))){var rows=scope.s.indicators("macro","ALL",12);assertEquals(6,rows.size());assertFalse(rows.stream().anyMatch(x->x.indicatorId().equals("kr-employment")||x.indicatorId().equals("kr-unemployment")));assertEquals(1,scope.s.indicators("macro","KR",12).size());assertEquals(4,scope.s.indicators("macro","US",12).size());}}
    @Test void bojMarketSeriesNotPolicyTarget(){try(ServiceScope scope=new ServiceScope(provider(mock(InsightHttp.class),false,false))){var row=scope.s.indicators("macro","JP",12).get(0);assertEquals(Status.UNSUPPORTED,row.status());assertNull(row.value());assertEquals("",row.seriesId());assertTrue(row.description().contains("FM01")&&row.description().contains("IR01"));}}
    @Test void naverDailyBudgetAndNoImmediateRetries(){
        var h=mock(InsightHttp.class);when(h.get(any(),anyMap())).thenReturn(news());var p=provider(h,false,true);p.configureNewsLimit(3);var clock=new InsightTest.Time();var s=new InsightService(p,clock);
        try{for(int i=0;i<3;i++){assertEquals(Status.OK,s.news("NAVER","KR","ECONOMY").status());clock.hours(1);}assertEquals("RATE_LIMITED",s.news("NAVER","KR","ECONOMY").reason());verify(h,times(3)).get(any(),anyMap());}finally{s.close();}
    }
    @Test void naverFailureBackoff(){var h=mock(InsightHttp.class);when(h.get(any(),anyMap())).thenThrow(new InsightHttp.Failure("AUTH_FAILED"));try(ServiceScope scope=new ServiceScope(provider(h,false,true))){assertEquals("AUTH_FAILED",scope.s.news("NAVER","KR","ECONOMY").reason());assertEquals("RATE_LIMITED",scope.s.news("NAVER","KR","ECONOMY").reason());verify(h,times(1)).get(any(),anyMap());assertEquals(5,scope.s.indicators("risk","ALL",12).size());}}
    @ParameterizedTest @ValueSource(ints={0,21}) void invalidBudgetRejected(int n){assertThrows(IllegalArgumentException.class,()->provider(mock(InsightHttp.class),false,false).configureNewsLimit(n));}
    static class ServiceScope implements AutoCloseable {final InsightService s;ServiceScope(InsightProviders p){s=new InsightService(p);}public void close(){s.close();}}
}
