package com.lee.AllInOneStocks.support;

import com.lee.AllInOneStocks.domain.account.repository.AccountRepository;
import com.lee.AllInOneStocks.domain.holding.repository.HoldingRepository;
import com.lee.AllInOneStocks.domain.order.repository.OrderRepository;
import com.lee.AllInOneStocks.domain.stock.repository.StockRepository;
import com.lee.AllInOneStocks.domain.user.repository.UserRepository;
import com.lee.AllInOneStocks.service.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest(properties = "spring.config.location=classpath:/application-test.yml")
@AutoConfigureMockMvc
public abstract class IsolatedApplicationTest {
    // Replace every application component that initiates external I/O.
    @MockitoBean protected KisWebSocketService kisWebSocketService;
    @MockitoBean protected KisAuthService kisAuthService;
    @MockitoBean protected MarketService marketService;
    @MockitoBean protected StockCrawlerService stockCrawlerService;
    @MockitoBean(name = "redisMessageListenerContainer")
    protected RedisMessageListenerContainer redisListener;
    @MockitoBean protected StockService stockService;

    @Autowired protected UserRepository users;
    @Autowired protected AccountRepository accounts;
    @Autowired protected HoldingRepository holdings;
    @Autowired protected StockRepository stocks;
    @MockitoSpyBean protected OrderRepository orders;

    @BeforeEach
    void clearTestDatabase() {
        SecurityContextHolder.clearContext();
        orders.deleteAll();
        holdings.deleteAll();
        accounts.deleteAll();
        users.deleteAll();
        stocks.deleteAll();
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }
}
