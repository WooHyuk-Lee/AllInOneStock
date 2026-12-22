package com.lee.AllInOneStocks.insights;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import static com.lee.AllInOneStocks.insights.InsightModels.*;

@Component
public class InsightProviders {
    static final String TRUCK_INDEX = "TRUCKD11";
    private final InsightHttp http;
    private final boolean enabled, fredEnabled, naverEnabled;
    private final String fredKey, naverId, naverKey;
    @Value("${insights.ecos-enabled:false}") private boolean ecosEnabled;
    @Value("${insights.ecos-key:}") private String ecosKey="";
    private int newsDailyLimit=20;
    @Value("${insights.naver-daily-limit:20}")
    void configureNewsLimit(int limit) {
        if(limit<1||limit>20)throw new IllegalArgumentException("NAVER daily limit must be 1..20");
        newsDailyLimit=limit;
    }
    public int newsDailyLimit(){return newsDailyLimit;}
    public InsightProviders(InsightHttp http, @Value("${insights.public-enabled:false}") boolean enabled,
            @Value("${insights.fred-enabled:false}") boolean fredEnabled, @Value("${insights.fred-key:}") String fredKey,
            @Value("${insights.naver-enabled:false}") boolean naverEnabled, @Value("${insights.naver-id:}") String naverId,
            @Value("${insights.naver-key:}") String naverKey) {
        this.http=http;this.enabled=enabled;this.fredEnabled=fredEnabled;this.fredKey=fredKey;
        this.naverEnabled=naverEnabled;this.naverId=naverId;this.naverKey=naverKey;
    }
    public boolean enabled(String provider) {
        return switch(provider) {
            case "FRED", TRUCK_INDEX -> fredEnabled&&!fredKey.isBlank();
            case "ECOS" -> ecosEnabled&&!ecosKey.isBlank();
            case "BLS", "BTS" -> enabled;
            default -> false;
        };
    }
    private String fredObservations(String series, int limit) {
        String url="https://api.stlouisfed.org/fred/series/observations?series_id="+series+
            "&file_type=json&sort_order=desc&limit="+limit+"&api_key="+URLEncoder.encode(fredKey,StandardCharsets.UTF_8);
        return http.get(URI.create(url),Map.of());
    }
    public Map<String,List<Point>> load(String provider) {
        if(!enabled(provider))throw new InsightHttp.Failure("NOT_CONFIGURED");
        if("BLS".equals(provider))return Map.of(
            "us-unemployment",InsightParsers.bls(http.get(URI.create("https://api.bls.gov/publicAPI/v1/timeseries/data/LNS14000000"),Map.of()),"LNS14000000"),
            "us-payroll",InsightParsers.monthlyChange(InsightParsers.bls(http.get(URI.create("https://api.bls.gov/publicAPI/v1/timeseries/data/CES0000000001"),Map.of()),"CES0000000001")));
        if("BTS".equals(provider))return Map.of("us-freight",InsightParsers.bts(http.get(URI.create("https://data.bts.gov/resource/bw6n-ddqk.json?$select=obs_date,tsi_freight&$order=obs_date%20DESC&$limit=37"),Map.of())));
        if(TRUCK_INDEX.equals(provider))
            return Map.of("us-trucking",InsightParsers.truckTonnage(fredObservations(TRUCK_INDEX,37)));
        if("FRED".equals(provider)) {
            Map<String,List<Point>> result=new HashMap<>();
            for(String id:List.of("DFEDTARL","DFEDTARU")) {
                result.put(id.equals("DFEDTARL")?"us-rate-lower":"us-rate-upper",InsightParsers.fred(fredObservations(id,800)));
            }
            var lo=result.get("us-rate-lower");var hi=result.get("us-rate-upper");
            InsightParsers.validateFredRange(lo,hi);
            return Map.copyOf(result);
        }
        if("ECOS".equals(provider)) {
            // Key is part of ECOS's required URL path; never log the URL or HTTP exception.
            if(!ecosKey.matches("[A-Za-z0-9]+"))throw new InsightHttp.Failure("AUTH_FAILED");
            LocalDate end=LocalDate.now(ZoneId.of("Asia/Seoul"));
            var format=java.time.format.DateTimeFormatter.BASIC_ISO_DATE;
            String url="https://ecos.bok.or.kr/api/StatisticSearch/"+ecosKey+"/json/kr/1/800/722Y001/D/"
                +end.minusMonths(25).format(format)+"/"+end.format(format)+"/0101000";
            return Map.of("kr-rate",InsightParsers.ecos(http.get(URI.create(url),Map.of())));
        }
        throw new InsightHttp.Failure("UNSUPPORTED");
    }
    // No response cache for news. Enable only after account pricing and display rights review.
    public News news(String provider,String region,String topic,Instant now) {
        if(provider.equals("GOOGLE"))return new News(provider,region,topic,Status.UNSUPPORTED,"RSS 재표시 권한·공식 지원 확인 전 연동 보류",null,List.of());
        if(!naverEnabled||naverId.isBlank()||naverKey.isBlank())return new News(provider,region,topic,Status.NOT_CONFIGURED,"NAVER API HUB 인증 및 요금·표시 조건 확인 필요",null,List.of());
        String term=Map.of("ECONOMY","경제","RATES","금리","JOBS","고용","TRADE","무역").get(topic);
        String q=URLEncoder.encode((region.equals("KR")?"한국 ":"해외 ")+term,StandardCharsets.UTF_8);
        String body=http.get(URI.create("https://naverapihub.apigw.ntruss.com/search/v1/news?query="+q+"&display=10&start=1&sort=date&format=json"),Map.of("X-NCP-APIGW-API-KEY-ID",naverId,"X-NCP-APIGW-API-KEY",naverKey));
        return new News(provider,region,topic,Status.OK,"NAVER 검색결과 · 검색어 범위이며 기사 국가 분류가 아님 · 시각은 제공 시각",now,InsightParsers.naver(body));
    }
    public boolean newsEnabled() {return naverEnabled&&!naverId.isBlank()&&!naverKey.isBlank();}
}
