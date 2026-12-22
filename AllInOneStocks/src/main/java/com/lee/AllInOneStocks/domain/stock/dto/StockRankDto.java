package com.lee.AllInOneStocks.domain.stock.dto;

import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class StockRankDto {
    private int rank;
    private String code;
    private String name;
    private String price;
    private String change;  // +6,050
    private String rate;    // +22.49%
}
