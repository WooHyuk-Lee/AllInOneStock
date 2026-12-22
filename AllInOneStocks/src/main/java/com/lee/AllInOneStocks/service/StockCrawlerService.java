package com.lee.AllInOneStocks.service;

import com.lee.AllInOneStocks.domain.stock.Stock;
import com.lee.AllInOneStocks.domain.stock.repository.StockRepository;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class StockCrawlerService {
    @Value("${market.mode:LIVE}") private String mode;

    @Value("${market.crawler.enabled:true}")
    private boolean crawlerEnabled;

    private final StockRepository stockRepository;

    // 서버 시작 시 자동으로 한 번 실행하고 싶다면 주석 해제 (단, 시간이 좀 걸림)
    // @PostConstruct
    public void initStocks() {
        if (stockRepository.count() > 100) {
            log.info("이미 종목 데이터가 존재합니다. 크롤링을 생략합니다.");
            return;
        }
        crawlAndSaveStocks();
    }

    @Transactional
    public void crawlAndSaveStocks() {
        if ("DEMO".equals(mode)) return;
        if (!crawlerEnabled) {
            log.info("External stock crawler disabled by configuration");
            return;
        }
        log.info("네이버 금융 데이터 크롤링 시작...");
        long startTime = System.currentTimeMillis();

        List<Stock> stockList = new ArrayList<>();

        // 코스피(0)와 코스닥(1) 둘 다 크롤링
        crawlMarket(0, stockList); // KOSPI
        crawlMarket(1, stockList); // KOSDAQ

        // DB 저장 (Batch Insert가 좋지만 간단하게 saveAll)
        // 중복 방지를 위해 기존 데이터 무시하거나 덮어씌우는 로직이 필요할 수 있음
        stockRepository.saveAll(stockList);

        long endTime = System.currentTimeMillis();
        log.info("크롤링 완료! 총 {}개 종목 저장됨. (소요시간: {}ms)", stockList.size(), endTime - startTime);
    }

    private void crawlMarket(int marketType, List<Stock> stockList) {
        String baseUrl = "https://finance.naver.com/sise/sise_market_sum.naver?sosok=" + marketType + "&page=";

        // [추가] marketType이 0이면 KOSPI, 1이면 KOSDAQ
        String marketName = (marketType == 0) ? "KOSPI" : "KOSDAQ";

        try {
            for (int i = 1; i <= 35; i++) {
                String url = baseUrl + i;
                Document doc = Jsoup.connect(url).get();
                Elements links = doc.select("table.type_2 tbody tr td a.tltle");

                if (links.isEmpty()) break;

                for (Element link : links) {
                    String name = link.text();
                    String href = link.attr("href");
                    String code = href.substring(href.lastIndexOf("=") + 1);

                    if (stockList.stream().noneMatch(s -> s.getCode().equals(code))) {
                        stockList.add(Stock.builder()
                                .code(code)
                                .name(name)
                                .market(marketName) // [추가] 시장 구분 저장
                                .build());
                    }
                }
                Thread.sleep(50); // 딜레이 조금 줄임
            }
        } catch (Exception e) {
            log.error("크롤링 중 에러 발생", e);
        }
    }
}
