package com.lee.AllInOneStocks.domain.kis.dto;

import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor
public class TokenResponseDto {
    private String access_token;
    private String token_type;
    private int expires_in; // 유효기간 (초 단위)
}