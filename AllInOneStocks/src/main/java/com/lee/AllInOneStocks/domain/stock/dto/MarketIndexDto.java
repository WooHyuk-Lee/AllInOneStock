package com.lee.AllInOneStocks.domain.stock.dto;

import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class MarketIndexDto {
    private String name;    // 코스피, 코스닥
    private String value;   // 2464.17
    private String change;  // -35.93
    private String rate;    // -1.44%
    private String status;  // RISE, FALL, STEADY (색상 결정용)
}
