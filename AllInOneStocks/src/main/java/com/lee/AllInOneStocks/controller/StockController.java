package com.lee.AllInOneStocks.controller;

import com.lee.AllInOneStocks.domain.stock.Stock;
import com.lee.AllInOneStocks.domain.stock.repository.StockRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/stocks")
@RequiredArgsConstructor
public class StockController {

    private final StockRepository stockRepository;
    private final com.lee.AllInOneStocks.service.MarketDataService marketData;

    @GetMapping("/market-status")
    public java.util.Map<String,Object> status() { return marketData.status(); }

    // 전체 종목 목록 가져오기 (메인 페이지용)
    @GetMapping
    public ResponseEntity<List<Stock>> getAllStocks() {
        return ResponseEntity.ok(stockRepository.findAll());
    }

    // 종목 검색 API
    @GetMapping("/search")
    public ResponseEntity<List<Stock>> searchStocks(@RequestParam String keyword) {
        return ResponseEntity.ok(stockRepository.findByNameContaining(keyword));
    }

    // 종목 코드로 종목 정보 단건 조회
    @GetMapping("/{code}")
    public ResponseEntity<Stock> getStockInfo(@PathVariable String code) {
        return ResponseEntity.ok(stockRepository.findById(code)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 종목입니다.")));
    }
}
