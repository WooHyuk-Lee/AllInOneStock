package com.lee.AllInOneStocks.insights;

import org.springframework.stereotype.Service;
import jakarta.annotation.PreDestroy;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static com.lee.AllInOneStocks.insights.InsightModels.*;

@Service
public class InsightService {
    private final InsightProviders providers;private final Clock clock;
    private final ThreadPoolExecutor pool=new ThreadPoolExecutor(2,2,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(3),r->{Thread t=new Thread(r,"insights-provider");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
    private final Map<String,InsightCache> caches=new HashMap<>();
    @org.springframework.beans.factory.annotation.Autowired
    public InsightService(InsightProviders providers){this(providers,Clock.systemUTC());}
    InsightService(InsightProviders providers,Clock clock){this.providers=providers;this.clock=clock;for(String p:List.of("BLS","BTS","FRED","ECOS",InsightProviders.TRUCK_INDEX))caches.put(p,new InsightCache(clock,pool));}
    @PreDestroy public void close(){pool.shutdownNow();}
    record Definition(String id,String name,String country,String unit,String provider,String code,String url,String description,String group,Status blocked,String reason) {
        // The paired daily rates and the monthly index refresh and fail independently.
        String slot() { return InsightProviders.TRUCK_INDEX.equals(code) ? code : provider; }
        boolean daily() { return "FRED".equals(slot()) || "ECOS".equals(slot()); }
    }
    private static final List<Definition> CATALOG=List.of(
        new Definition("us-unemployment","미국 실업률","US","%","BLS","LNS14000000","https://data.bls.gov/timeseries/LNS14000000","U-3 실업률 · 계절조정. 상승·하락은 투자 판단 신호가 아닙니다.","macro",null,""),
        new Definition("us-payroll","미국 비농업 신규 고용","US","천 명","BLS","CES0000000001 · 월 차분","https://data.bls.gov/timeseries/CES0000000001","계절조정 총고용의 전월 대비 증감. 현재 발표본 기준이며 이전 발표본의 수정 폭은 아닙니다.","macro",null,""),
        new Definition("kr-rate","한국 기준금리","KR","%","ECOS","722Y001 / 0101000 / D","https://ecos.bok.or.kr/","한국은행 기준금리 · 일별 연율 %. 공식 관측일이며 정책 의결일과 구별합니다.","macro",null,""),
        new Definition("us-rate-lower","미국 목표금리 하한","US","%","FRED","DFEDTARL","https://fred.stlouisfed.org/series/DFEDTARL","연준 연방기금 목표 범위 하한 · 일별 비계절조정. 실효금리와 다릅니다.","macro",null,""),
        new Definition("us-rate-upper","미국 목표금리 상한","US","%","FRED","DFEDTARU","https://fred.stlouisfed.org/series/DFEDTARU","연준 연방기금 목표 범위 상한 · 동일 기준일 하한과 함께 확인하세요.","macro",null,""),
        new Definition("jp-rate","일본 정책금리","JP","%","BOJ","","https://www.boj.or.jp/en/mopo/outline/","정책 목표를 확인해야 하며, FM01 실제 콜금리·IR01 기준대출금리를 대신 사용하지 않습니다.","macro",Status.UNSUPPORTED,"공식 API의 정책 목표 직접 계열 미확정 · 실제 시장금리로 대체하지 않음"),
        new Definition("us-freight","미국 종합 화물운송지수","US","지수 (2000=100)","BTS","bw6n-ddqk / tsi_freight","https://data.bts.gov/d/bw6n-ddqk","Freight TSI · 월별 계절조정. 트럭·철도·수운·파이프라인·항공의 화물 운송 활동을 종합합니다.","risk",null,""),
        new Definition("us-trucking","미국 트럭 운송지수 (ATA 기반)","US","지수 (2015=100)","FRED",InsightProviders.TRUCK_INDEX,
            "https://fred.stlouisfed.org/series/TRUCKD11","Truck Tonnage Index · 월별 계절조정. 미국 교통통계국(BTS)이 ATA 월간 보고서를 바탕으로 산출한 트럭 화물 중량 지수입니다.","risk",null,""),
        new Definition("us-buffett","미국 버핏 지표","US","%","시총 원천 미확정 / 미국 GDP","","https://fred.stlouisfed.org/news/2024/04/fred-will-remove-wilshire-index-data-on-june-3-2024","미국 전체 주식 시총 ÷ 동일 분기 미국 명목 GDP(연율) × 100. 같은 USD 단위로 계산해야 하며 적정 가치 확정 신호가 아닙니다.","risk",Status.UNSUPPORTED,"최신 적법 시총 원천·비교 기간 미확보, 중단된 Wilshire 값 사용 안 함"),
        new Definition("kr-margin","한국 신용거래융자 잔고","KR","원 · 단위 확인 전 미표시","금융투자협회","","https://freesis.kofia.or.kr/","국내 신용거래융자 잔고. 미국 마진 계좌와 집계 범위가 달라 단순 비교하지 않습니다.","risk",Status.UNSUPPORTED,"공식 자동조회·재표시 허용 범위 확인 필요"),
        new Definition("us-margin","미국 마진계좌 차입 잔고","US","백만 USD","FINRA","Margin Statistics / Debit Balances","https://www.finra.org/rules-guidance/key-topics/margin-accounts/margin-statistics","월말 고객 증권 마진계좌 debit balance. 신용잔액 항목과 구별합니다.","risk",Status.UNSUPPORTED,"공식 data feed 없음, 자동 수집·재배포 보류")
    );
    public List<Series> indicators(String group,String country,int months) {
        Map<String,InsightCache.Snapshot> snapshots=new HashMap<>();List<Series> result=new ArrayList<>();
        for(Definition d:CATALOG) {
            if(!d.group.equals(group)||!country.equals("ALL")&&!d.country.equals(country))continue;
            InsightCache.Snapshot s=d.blocked!=null?new InsightCache.Snapshot(Map.of(),null,null,d.blocked,d.reason):
                snapshots.computeIfAbsent(d.slot(),p->caches.get(p).get(providers.enabled(p),()->providers.load(p)));
            result.add(normalize(d,s,months,clock.instant()));
        }
        return result;
    }
    static Series normalize(Definition d,InsightCache.Snapshot s,int months,Instant now) {
        List<Point> all=s.data().getOrDefault(d.id,List.of());boolean daily=d.daily();LocalDate today=LocalDate.ofInstant(now,ZoneOffset.UTC);
        List<Point> valid=all.stream().filter(p->{LocalDate date=daily?LocalDate.parse(p.period()):YearMonth.parse(p.period()).atDay(1);return !date.isAfter(today);}).toList();
        Point last=valid.isEmpty()?null:valid.get(valid.size()-1);BigDecimal previous=null,year=null;
        if(last!=null) {
            String prev=daily?LocalDate.parse(last.period()).minusDays(1).toString():YearMonth.parse(last.period()).minusMonths(1).toString();
            String yr=daily?LocalDate.parse(last.period()).minusYears(1).toString():YearMonth.parse(last.period()).minusYears(1).toString();
            for(Point p:valid){if(p.period().equals(prev))previous=p.value();if(p.period().equals(yr))year=p.value();}
        }
        Status status=s.status();String reason=s.reason();
        if(last==null && status==Status.OK){status=Status.UNAVAILABLE;reason="NO_VALID_OBSERVATIONS";}
        if(last!=null && status==Status.OK) {
            LocalDate date=daily?LocalDate.parse(last.period()):YearMonth.parse(last.period()).atEndOfMonth();
            if(date.isBefore(today.minusDays(daily?7:90))){status=Status.STALE;reason="OLD_OBSERVATION";}
        }
        LocalDate from=today.minusMonths(months).withDayOfMonth(1);
        List<Point> history=valid.stream().filter(p->!(daily?LocalDate.parse(p.period()):YearMonth.parse(p.period()).atDay(1)).isBefore(from)).toList();
        return new Series(d.id,d.name,d.country,d.unit,d.provider,d.code,d.url,d.description,daily?"DAILY":"MONTHLY",status,reason,last==null?null:last.period(),last==null?null:last.value(),previous,
            previous==null?null:last.value().subtract(previous),year==null?null:last.value().subtract(year),null,s.fetchedAt(),s.attemptedAt(),history);
    }
    private final java.util.concurrent.locks.ReentrantLock newsLock=new java.util.concurrent.locks.ReentrantLock();
    private Instant nextNews=Instant.MIN,newsWindow=Instant.MIN;private int newsCalls;
    public News news(String provider,String region,String topic) {
        Instant now=clock.instant();
        if(provider.equals("GOOGLE")||!providers.newsEnabled())return providers.news(provider,region,topic,now);
        if(!newsLock.tryLock())return new News(provider,region,topic,Status.UNAVAILABLE,"REFRESHING",null,List.of());
        try {
            if(now.isAfter(newsWindow.plus(Duration.ofDays(1)))){newsWindow=now;newsCalls=0;}
            if(now.isBefore(nextNews)||newsCalls>=providers.newsDailyLimit())return new News(provider,region,topic,Status.UNAVAILABLE,"RATE_LIMITED",null,List.of());
            newsCalls++;nextNews=now.plusSeconds(30);
            return providers.news(provider,region,topic,now);
        } catch(InsightHttp.Failure e){nextNews=now.plusSeconds(300);return new News(provider,region,topic,Status.UNAVAILABLE,e.reason,null,List.of());}
        finally {newsLock.unlock();}
    }
}
