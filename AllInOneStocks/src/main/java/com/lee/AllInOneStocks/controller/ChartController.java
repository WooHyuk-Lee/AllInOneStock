package com.lee.AllInOneStocks.controller;

import com.lee.AllInOneStocks.domain.stock.repository.StockRepository;
import com.lee.AllInOneStocks.service.*;
import org.springframework.beans.factory.annotation.Autowired;
import java.time.Clock;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
public class ChartController {
    private final DemoChartHistory history;
    private final MarketDataService market;
    private final StockRepository stocks;

    private final Clock clock;

    @Autowired
    public ChartController(DemoChartHistory history, MarketDataService market, StockRepository stocks) {
        this(history, market, stocks, Clock.systemUTC());
    }

    public ChartController(DemoChartHistory history, MarketDataService market, StockRepository stocks, Clock clock) {
        this.history = history;
        this.market = market;
        this.stocks = stocks;
        this.clock = clock;
    }

    @GetMapping("/api/market/chart")
    public Map<String,Object> chart(@RequestParam String code,
            @RequestParam(defaultValue="1m") String interval,
            @RequestParam(defaultValue="120") int limit,
            @RequestParam(required=false) String mode) {
        if (!code.matches("[A-Z0-9]{6}") || !Set.of("1m","1d").contains(interval) || limit < 1 || limit > ("1d".equals(interval)?240:120)
                || (mode != null && !market.mode().equals(mode)))
            throw new IllegalArgumentException("Invalid chart request");
        boolean demo = "DEMO".equals(market.mode());
        if (demo ? !Set.of("D00001","D00002").contains(code) : code.startsWith("D") || !stocks.existsById(code))
            throw new IllegalArgumentException("Unknown chart symbol");
        var window = demo && "1m".equals(interval) ? history.minuteWindow(code, limit, clock) : null;
        long now = window == null ? clock.millis() : window.asOf();
        var bars = !demo ? List.of() : "1d".equals(interval) ? history.dailySnapshot(code,limit,now)
                : window.bars();
        Map<String,Object> response = new LinkedHashMap<>(Map.of("code",code,"mode",market.mode(),"source",market.mode(),"interval",interval,
                "generation",market.feedGeneration(),"bars",bars,"status",!demo ? "UNSUPPORTED" : bars.isEmpty() ? "EMPTY" : "OK",
                "storage","PROCESS_MEMORY","simulation",demo ? "1d".equals(interval)?"VIRTUAL_WEEKDAY_SCENARIO":"NOMINAL_PRESTART_REPLAY" : "NONE"));
        if (window != null) response.put("asOf", window.asOf());
        response.put("timeZone","Asia/Seoul");
        response.put("calendar", "DEMO".equals(market.mode()) ? "VIRTUAL_MON_FRI_NO_KRX_HOLIDAYS" : "UNSUPPORTED");
        response.put("volumeSemantics",demo?"SIMULATED_INTERVAL_TOTAL":"UNAVAILABLE");
        response.put("adjustment",demo ? "UNADJUSTED_SIMULATION" : "UNSPECIFIED");
        response.put("maxLookbackMs","1d".equals(interval) ? 400L*86400000 : 120L*60000);
        return response;
    }
}
