package com.lee.AllInOneStocks.controller;
import com.lee.AllInOneStocks.service.PortfolioService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.Authentication;
@RestController @RequiredArgsConstructor
public class PortfolioController {
 private final PortfolioService portfolios;
 @GetMapping("/api/user/portfolio") public PortfolioService.Portfolio get(Authentication auth){return portfolios.get(auth.getName());}
}
