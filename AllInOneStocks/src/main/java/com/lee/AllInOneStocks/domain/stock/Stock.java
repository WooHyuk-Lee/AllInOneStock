package com.lee.AllInOneStocks.domain.stock;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Getter
@Builder // <--- 이 친구가 있어야 Stock.builder() 사용 가능
@NoArgsConstructor(access = AccessLevel.PROTECTED) // JPA 필수
@AllArgsConstructor // <--- Builder 패턴 사용 시 필수
@Table(name = "stocks")
public class Stock {

    @Id
    @Column(name = "stock_code")
    private String code;

    private String name;

    private String market; // [추가] "KOSPI" 또는 "KOSDAQ" 저장
}
