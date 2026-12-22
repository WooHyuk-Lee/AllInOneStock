package com.lee.AllInOneStocks.controller;

import com.lee.AllInOneStocks.domain.stock.dto.MarketIndexDto;
import com.lee.AllInOneStocks.domain.stock.dto.NewsDto;
import com.lee.AllInOneStocks.domain.stock.dto.StockRankDto;
import com.lee.AllInOneStocks.service.MarketService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/market")
@RequiredArgsConstructor
public class MarketController {

    private final MarketService marketService;

    @GetMapping("/popular")
    public List<StockRankDto> getPopular() {
        return marketService.getPopularStocks();
    }

    @GetMapping("/rankings")
    public Map<String, List<StockRankDto>> getRankings(@RequestParam(defaultValue = "0") int marketType) {
        // 급상승(RISE)과 급하락(FALL)을 한 번에 리턴
        return Map.of(
                "rise", marketService.getRankings("RISE", marketType),
                "fall", marketService.getRankings("FALL", marketType)
        );
    }

    @GetMapping("/news")
    public List<NewsDto> getNews() {
        return marketService.getMainNews();
    }
}
