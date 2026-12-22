package com.lee.AllInOneStocks.domain.stock.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RealTimeStockDto {
    private String code;      // 종목코드 (MKSC_SHRN_ISCD)
    private String time;      // 체결시간 (STCK_CNTG_HOUR)
    private Long price;       // 현재가 (STCK_PRPR)
    private Long change;      // 전일대비 (PRDY_VRSS)
    private Double rate;      // 등락률 (PRDY_CTRT)
    private Long volume;      // 누적거래량 (ACML_VOL)
}
