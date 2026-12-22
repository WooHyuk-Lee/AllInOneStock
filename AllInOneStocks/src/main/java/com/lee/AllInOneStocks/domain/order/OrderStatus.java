package com.lee.AllInOneStocks.domain.order;

public enum OrderStatus {
    PENDING,        // 대기중 (미체결)
    PARTIAL_FILLED, // 부분 체결
    FILLED,         // 체결 완료
    CANCELLED       // 취소됨
}
