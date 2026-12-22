package com.lee.AllInOneStocks.domain.order.dto;

import lombok.Getter;
import lombok.NoArgsConstructor;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

@Getter
@NoArgsConstructor
public class OrderRequestDto {
    @NotBlank
    @Pattern(regexp = "[0-9A-Z]{6}")
    private String stockCode;
    @NotNull
    @Positive
    @JsonDeserialize(using = OrderQuantityDeserializer.class)
    private Integer quantity;
}
