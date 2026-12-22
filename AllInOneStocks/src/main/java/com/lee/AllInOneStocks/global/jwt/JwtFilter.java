package com.lee.AllInOneStocks.global.jwt;

import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.dao.QueryTimeoutException;
import java.util.Optional;
import com.lee.AllInOneStocks.domain.user.User;
import com.lee.AllInOneStocks.domain.user.repository.UserRepository;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;

@RequiredArgsConstructor
public class JwtFilter extends OncePerRequestFilter {

    private final JwtTokenProvider tokenProvider;
    private final UserRepository userRepository;

    private final HandlerExceptionResolver errors;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        // 1. 헤더에서 토큰 추출 ("Bearer {token}")
        String token = resolveToken(request);

        // 2. 토큰이 유효하면 인증 정보 설정
        var subject = tokenProvider.verifiedSubject(token);
        if (subject.isPresent()) {
            Optional<User> current;
            try {
                current = userRepository.findByEmail(subject.get());
            } catch (DataAccessResourceFailureException | CannotCreateTransactionException | QueryTimeoutException unavailable) {
                errors.resolveException(request, response, null, unavailable);
                return;
            }
            // Resolve roles from the database, never from request parameters or JWT claims.
            current.ifPresent(user -> {
                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(user.getEmail(), null,
                                Collections.singleton(new SimpleGrantedAuthority("ROLE_" + user.getRole().name())));
                SecurityContextHolder.getContext().setAuthentication(authentication);
            });
        }

        filterChain.doFilter(request, response);
    }

    private String resolveToken(HttpServletRequest request) {
        String bearerToken = request.getHeader("Authorization");
        if (bearerToken != null && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7);
        }
        return null;
    }
}
