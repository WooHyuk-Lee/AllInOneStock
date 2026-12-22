package com.lee.AllInOneStocks.controller;

import com.lee.AllInOneStocks.service.StockCrawlerService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminController {

    private final StockCrawlerService stockCrawlerService;

    // 이 API를 호출하면 크롤링이 시작됩니다.
    @PostMapping("/refresh-stocks")
    public ResponseEntity<String> refreshStocks() {
        stockCrawlerService.crawlAndSaveStocks();
        return ResponseEntity.ok("전 종목 크롤링 및 업데이트가 완료되었습니다.");
    }
}
