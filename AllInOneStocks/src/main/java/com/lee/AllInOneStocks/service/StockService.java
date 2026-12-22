package com.lee.AllInOneStocks.service;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
@Service @RequiredArgsConstructor
public class StockService {
 private final MarketDataService marketData;
 public Long getCurrentPrice(String code) { return marketData.price(code); }
}
