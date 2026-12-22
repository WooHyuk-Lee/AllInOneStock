package com.lee.AllInOneStocks.domain.stock.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import java.util.List;

@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderBookDto {
    private String code;
    private List<OrderBookLevel> askLevels; // 매도 호가
    private List<OrderBookLevel> bidLevels; // 매수 호가

    @Getter
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class OrderBookLevel {
        private String price;
        private String quantity;
    }
}