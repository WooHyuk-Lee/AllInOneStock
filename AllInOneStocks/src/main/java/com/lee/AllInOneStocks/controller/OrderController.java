package com.lee.AllInOneStocks.controller;

import com.lee.AllInOneStocks.domain.order.dto.OrderRequestDto;
import com.lee.AllInOneStocks.service.OrderService;
import com.lee.AllInOneStocks.service.UserService;
import lombok.RequiredArgsConstructor;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestHeader;

@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderController {

    private final OrderService orderService;
    private final UserService userService; // 이메일로 User ID 찾는 메서드 필요

    @PostMapping("/buy")
    public ResponseEntity<String> buyStock(@Valid @RequestBody OrderRequestDto requestDto, @RequestHeader("Idempotency-Key") String idempotencyKey) {

        // 1. 현재 로그인한 사용자 이메일 가져오기
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        String email = authentication.getName();

        // 2. 이메일로 User ID 조회 (UserService에 해당 메서드 추가 필요)
        // 편의상 UserService에 getUserByEmail()이 있다고 가정하거나, 직접 Repo 조회
        Long userId = userService.getUserIdByEmail(email);

        // 3. 주문 실행
        orderService.buy(userId, requestDto.getStockCode(), requestDto.getQuantity(), idempotencyKey);

        return ResponseEntity.ok("매수 주문이 성공적으로 체결되었습니다.");
    }

    @PostMapping("/sell")
    public ResponseEntity<String> sellStock(@Valid @RequestBody OrderRequestDto requestDto, @RequestHeader("Idempotency-Key") String idempotencyKey) {

        // 1. 사용자 인증 정보 가져오기
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        String email = authentication.getName();
        Long userId = userService.getUserIdByEmail(email);

        // 2. 매도 주문 실행
        orderService.sell(userId, requestDto.getStockCode(), requestDto.getQuantity(), idempotencyKey);

        return ResponseEntity.ok("매도 주문이 성공적으로 체결되었습니다.");
    }
}
