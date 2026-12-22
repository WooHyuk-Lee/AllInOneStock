package com.lee.AllInOneStocks.domain.kis.dto;

import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class TokenRequestDto {
    private String grant_type;
    private String appkey;
    private String appsecret;
}
