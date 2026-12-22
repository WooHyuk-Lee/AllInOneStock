package com.lee.AllInOneStocks.service;

import com.lee.AllInOneStocks.domain.stock.dto.MarketIndexDto;
import com.lee.AllInOneStocks.domain.stock.dto.NewsDto;
import com.lee.AllInOneStocks.domain.stock.dto.StockRankDto;
import lombok.RequiredArgsConstructor;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
@RequiredArgsConstructor
public class MarketService {
    private final MarketDataService marketData;

    // 시가총액 상위 10개 종목 가져오기
    public List<StockRankDto> getPopularStocks() {
        if (marketData.mode().equals("DEMO")) return List.of(
            StockRankDto.builder().rank(1).code("D00001").name("DEMO D00001").price("100,000").change("0").rate("0%").build(),
            StockRankDto.builder().rank(2).code("D00002").name("DEMO D00002").price("50,000").change("0").rate("0%").build());
        List<StockRankDto> list = new ArrayList<>();
        try {
            // 네이버 시가총액 페이지 접속
            Document doc = Jsoup.connect("https://finance.naver.com/sise/sise_market_sum.naver")
                    .userAgent("Mozilla/5.0")
                    .timeout(3000)
                    .get();

            Elements rows = doc.select("table.type_2 tbody tr");

            int count = 0;
            for (Element row : rows) {
                if (count >= 10) break; // 10개만 가져옴
                // 구분선이나 빈 행 제외
                if (row.select("td").size() <= 1) continue;

                // 데이터 파싱
                String name = row.select(".tltle").text();
                String href = row.select(".tltle").attr("href");
                String code = href.substring(href.lastIndexOf("=") + 1);

                String price = row.select("td:nth-child(3)").text();
                String change = row.select("td:nth-child(4)").text(); // 전일비
                String rate = row.select("td:nth-child(5)").text();   // 등락률

                // 상승/하락 여부 판단 (이미지가 있는지, 혹은 부호로 확인)
                // 간단하게 rate에 '-'가 있으면 하락으로 간주

                list.add(StockRankDto.builder()
                        .rank(count + 1)
                        .code(code)
                        .name(name)
                        .price(price)
                        .change(change)
                        .rate(rate)
                        .build());
                count++;
            }
        } catch (Exception e) {
            // 에러 시 더미 데이터 (화면 깨짐 방지)
            for(int i=1; i<=10; i++) {
                list.add(StockRankDto.builder().rank(i).code("005930").name("데이터 로딩 실패").price("-").change("-").rate("0%").build());
            }
        }
        return list;
    }

    // 2. 급상승/급하락 랭킹 (탭 구분: 0=전체/코스피, 1=코스닥)
    // type: RISE(상승), FALL(하락)
    public List<StockRankDto> getRankings(String type, int marketType) {
        if (marketData.mode().equals("DEMO")) return getPopularStocks();
        List<StockRankDto> list = new ArrayList<>();
        String url = type.equals("RISE")
                ? "https://finance.naver.com/sise/sise_rise.naver?sosok=" + marketType
                : "https://finance.naver.com/sise/sise_fall.naver?sosok=" + marketType;

        try {
            Document doc = Jsoup.connect(url).get();
            Elements rows = doc.select("table.type_2 tbody tr");

            int rank = 1;
            for (Element row : rows) {
                if (list.size() >= 5) break; // Top 5만
                if (row.select("td").size() <= 1) continue; // 구분선 제외

                String name = row.select(".tltle").text();
                String href = row.select(".tltle").attr("href");
                String code = href.substring(href.lastIndexOf("=") + 1);
                String price = row.select("td:nth-child(3)").text();
                String change = row.select("td:nth-child(4)").text();
                String rate = row.select("td:nth-child(5)").text();

                list.add(StockRankDto.builder()
                        .rank(rank++).code(code).name(name).price(price).change(change).rate(rate)
                        .build());
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return list;
    }

    // 3. 주요 뉴스
    public List<NewsDto> getMainNews() {
        if (marketData.mode().equals("DEMO")) return List.of();
        List<NewsDto> list = new ArrayList<>();
        try {
            Document doc = Jsoup.connect("https://finance.naver.com/news/").get();
            Elements newsList = doc.select(".main_news > ul > li");

            for (Element el : newsList) {
                if (list.size() >= 6) break;
                Element linkEl = el.selectFirst("a");
                String title = linkEl.text();
                String link = "https://finance.naver.com" + linkEl.attr("href");
                String press = el.select(".press").text();
                String time = el.select(".wdate").text();

                list.add(NewsDto.builder().title(title).link(link).press(press).time(time).build());
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return list;
    }
}
