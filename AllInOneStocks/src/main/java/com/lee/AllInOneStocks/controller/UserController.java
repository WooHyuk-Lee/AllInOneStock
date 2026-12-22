package com.lee.AllInOneStocks.controller;

import com.lee.AllInOneStocks.domain.account.Account;
import com.lee.AllInOneStocks.domain.account.repository.AccountRepository;
import com.lee.AllInOneStocks.domain.holding.repository.HoldingRepository;
import com.lee.AllInOneStocks.domain.user.User;
import com.lee.AllInOneStocks.service.UserService;
import com.lee.AllInOneStocks.global.security.AccountOwnership;
import lombok.Builder;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/user")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;
    private final AccountRepository accountRepository;
    private final HoldingRepository holdingRepository;

    // 내 정보 조회 (잔액 + 보유주식)
    @GetMapping("/me")
    public ResponseEntity<MyPageDto> getMyInfo() {
        String email = SecurityContextHolder.getContext().getAuthentication().getName();
        Long userId = userService.getUserIdByEmail(email);

        Account account = accountRepository.findByUserId(userId)
                .orElseThrow(() -> new IllegalArgumentException("계좌가 존재하지 않습니다."));
        AccountOwnership.requireOwner(account.getUser());

        List<HoldingDto> holdings = holdingRepository.findAllByUserId(userId).stream()
                .map(h -> HoldingDto.builder()
                        .stockName(h.getStock().getName())
                        .stockCode(h.getStock().getCode())
                        .quantity(h.getQuantity())
                        .avgPrice(h.getAvgPrice())
                        .build())
                .collect(Collectors.toList());

        return ResponseEntity.ok(MyPageDto.builder()
                .email(email)
                .nickname("슈퍼개미") // User 엔티티에 닉네임 있으면 가져오기
                .balance(account.getBalance())
                .holdings(holdings)
                .build());
    }

    // DTO 내부 클래스
    @Getter @Builder
    public static class MyPageDto {
        private String email;
        private String nickname;
        private Long balance;
        private List<HoldingDto> holdings;
    }

    @Getter @Builder
    public static class HoldingDto {
        private String stockName;
        private String stockCode;
        private int quantity;
        private Long avgPrice;
    }
}
