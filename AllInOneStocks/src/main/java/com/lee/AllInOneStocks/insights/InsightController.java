package com.lee.AllInOneStocks.insights;

import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import static com.lee.AllInOneStocks.insights.InsightModels.*;

@RestController
@RequestMapping("/api/market/insights")
public class InsightController {
    private static final org.slf4j.Logger DIAGNOSTICS=org.slf4j.LoggerFactory.getLogger("insights.diagnostics");
    private final java.util.concurrent.atomic.AtomicLong requests=new java.util.concurrent.atomic.AtomicLong();
    private final InsightService service;
    public InsightController(InsightService service){this.service=service;}
    @GetMapping("/indicators")
    public ResponseEntity<List<Series>> indicators(@RequestParam(defaultValue="macro") String group,
            @RequestParam(defaultValue="ALL") String country,@RequestParam(defaultValue="12") int months) {
        check(Set.of("macro","risk").contains(group)&&Set.of("ALL","KR","US","JP").contains(country)&&Set.of(6,12,24).contains(months));
        DIAGNOSTICS.debug("insight-api kind=indicators count={}",requests.incrementAndGet());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.indicators(group,country,months));
    }
    @GetMapping("/news")
    public ResponseEntity<News> news(@RequestParam(defaultValue="NAVER") String provider,
            @RequestParam(defaultValue="KR") String region,@RequestParam(defaultValue="ECONOMY") String topic) {
        check(Set.of("NAVER","GOOGLE").contains(provider)&&Set.of("KR","GLOBAL").contains(region)&&Set.of("ECONOMY","RATES","JOBS","TRADE").contains(topic));
        DIAGNOSTICS.debug("insight-api kind=news count={}",requests.incrementAndGet());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.news(provider,region,topic));
    }
    private static void check(boolean valid){if(!valid)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Unsupported insight selection");}
}
