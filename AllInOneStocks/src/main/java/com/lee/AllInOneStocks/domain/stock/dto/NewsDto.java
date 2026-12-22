package com.lee.AllInOneStocks.domain.stock.dto;

import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class NewsDto {
    private String title;
    private String link;
    private String press; // 언론사
    private String time;
}

