package com.lee.AllInOneStocks.service;

import com.lee.AllInOneStocks.domain.account.Account;
import com.lee.AllInOneStocks.domain.account.repository.AccountRepository;
import com.lee.AllInOneStocks.domain.user.User;
import com.lee.AllInOneStocks.domain.user.dto.LoginRequestDto;
import com.lee.AllInOneStocks.domain.user.dto.SignupRequestDto;
import com.lee.AllInOneStocks.domain.user.repository.UserRepository;
import com.lee.AllInOneStocks.global.jwt.JwtTokenProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class UserService {

    private final com.lee.AllInOneStocks.global.config.ServiceSurface surface;
    private final UserRepository userRepository;
    private final AccountRepository accountRepository; // 계좌 레포지토리 (가정)
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;

    @Transactional
    public Long signup(SignupRequestDto requestDto) {
        if (userRepository.existsByEmail(requestDto.getEmail())) {
            throw new IllegalArgumentException("이미 가입된 이메일입니다.");
        }

        // 1. 유저 저장
        User user = User.builder()
                .email(requestDto.getEmail())
                .nickname(requestDto.getNickname())
                .password(passwordEncoder.encode(requestDto.getPassword()))
                .build();
        userRepository.save(user);

        if (surface.demo()) {
            Account account = Account.builder().user(user).balance(50000000L).build();
            accountRepository.save(account);
        }

        return user.getId();
    }

    @Transactional(readOnly = true)
    public String login(LoginRequestDto requestDto) {
        User user = userRepository.findByEmail(requestDto.getEmail())
                .orElseThrow(() -> new IllegalArgumentException("가입되지 않은 이메일입니다."));

        if (!passwordEncoder.matches(requestDto.getPassword(), user.getPassword())) {
            throw new IllegalArgumentException("비밀번호가 일치하지 않습니다.");
        }

        return jwtTokenProvider.createToken(user.getEmail());
    }

    public Long getUserIdByEmail(String email) {
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalArgumentException("User not found"))
                .getId();
    }
}
