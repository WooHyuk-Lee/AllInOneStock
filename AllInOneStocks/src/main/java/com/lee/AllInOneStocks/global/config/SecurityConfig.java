package com.lee.AllInOneStocks.global.config;

import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.beans.factory.annotation.Qualifier;
import com.lee.AllInOneStocks.global.jwt.JwtFilter;
import com.lee.AllInOneStocks.global.jwt.JwtTokenProvider;
import com.lee.AllInOneStocks.domain.user.repository.UserRepository;
import jakarta.servlet.DispatcherType;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final ServiceSurface surface;
    private final JwtTokenProvider jwtTokenProvider;
    private final UserRepository userRepository;

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(); // 비밀번호 암호화 (필수)
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http,
            @Qualifier("handlerExceptionResolver")
            HandlerExceptionResolver exceptionResolver) throws Exception {
        http
                .csrf(csrf -> csrf.disable()) // REST API이므로 CSRF 보안 불필요
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS)) // 세션 미사용 (JWT 사용)
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) -> response.sendError(401))
                        .accessDeniedHandler((request, response, exception) -> response.sendError(403)))
                .authorizeHttpRequests(auth -> {
                    if (!surface.demo()) {
                        auth.requestMatchers(org.springframework.http.HttpMethod.GET, "/api/catalog/**").permitAll()
                            .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/orders/by-key", "/api/orders/recovery-scope").authenticated()
                            .requestMatchers("/api/orders/**", "/api/user/**", "/api/stocks/**", "/api/market/chart",
                                    "/api/market/popular", "/api/market/rankings", "/api/market/news",
                                    "/api/admin/refresh-stocks").denyAll();
                    }
                    auth.requestMatchers(org.springframework.http.HttpMethod.GET, "/api/service", "/api/service/market", "/api/paper/fixture-chart").permitAll()
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/api/test/**").denyAll()
                        .requestMatchers("/api/admin/**", "/api/market/kis/status",
                                "/api/market/kis/opening-day", "/api/market/kis/vi-history").hasRole("ADMIN")
                        // 누구나 접근 가능
                        .requestMatchers("/api/health", "/api/auth/**", "/ws-stomp/**", "/ws-market-detail/**", "/api/stocks/**", "/api/market/**").permitAll()
                        // 나머지는 인증 필요
                        .anyRequest().authenticated();
                })
                .addFilterBefore(new JwtFilter(jwtTokenProvider, userRepository, exceptionResolver), UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
}
