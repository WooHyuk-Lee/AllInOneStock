package com.lee.AllInOneStocks;

import com.lee.AllInOneStocks.domain.account.Account;
import com.lee.AllInOneStocks.domain.holding.Holding;
import com.lee.AllInOneStocks.domain.stock.Stock;
import com.lee.AllInOneStocks.domain.user.User;
import com.lee.AllInOneStocks.domain.user.UserRole;
import com.lee.AllInOneStocks.global.jwt.JwtTokenProvider;
import com.lee.AllInOneStocks.support.IsolatedApplicationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(OutputCaptureExtension.class)
class SecurityApiIntegrationTest extends IsolatedApplicationTest {
    @Autowired MockMvc mvc;
    @Autowired JwtTokenProvider tokens;
    @Autowired JdbcTemplate jdbc;
    User owner;
    User other;
    User admin;
    String ownerToken;
    String adminToken;
    Long otherAccountId;

    @BeforeEach
    void seed() {
        owner = createUser("owner@example.test", UserRole.USER);
        other = createUser("other@example.test", UserRole.USER);
        admin = createUser("admin@example.test", UserRole.ADMIN);
        accounts.save(Account.builder().user(owner).balance(10000L).build());
        otherAccountId = accounts.save(Account.builder().user(other).balance(90000L).build()).getId();
        Stock stock = stocks.save(Stock.builder().code("005930").name("Test stock").market("KOSPI").build());
        holdings.save(Holding.builder().user(other).stock(stock).quantity(7).avgPrice(1500L).build());
        ownerToken = tokens.createToken(owner.getEmail());
        adminToken = tokens.createToken(admin.getEmail());
        when(stockService.getCurrentPrice("005930")).thenReturn(2000L);
    }

    @Test
    void diagnosticsRequireCurrentAdminRole() throws Exception {
        var path = "/api/market/kis/status";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization", "Bearer " + ownerToken)).andExpect(status().isForbidden());
        mvc.perform(get(path).header("Authorization", "Bearer " + adminToken)).andExpect(status().isOk());
        jdbc.update("update users set role='USER' where email=?", admin.getEmail());
        mvc.perform(get(path).header("Authorization", "Bearer " + adminToken)).andExpect(status().isForbidden());
    }

    @Test
    void historyAndLookupCannotExposeAnotherUsersOrder() throws Exception {
        var order = orders.save(com.lee.AllInOneStocks.domain.order.Order.builder().user(other)
          .stock(stocks.findById("005930").orElseThrow()).type(com.lee.AllInOneStocks.domain.order.OrderType.BUY)
          .quantity(1).filledQuantity(1).price(2000L).status(com.lee.AllInOneStocks.domain.order.OrderStatus.FILLED).idempotencyKey("other-key").build());
        mvc.perform(get("/api/orders?userId="+other.getId()).header("Authorization",bearer(ownerToken)))
          .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(get("/api/orders/"+order.getId()).header("Authorization",bearer(ownerToken))).andExpect(status().isNotFound());
        mvc.perform(get("/api/orders/by-key?key=other-key").header("Authorization",bearer(ownerToken)))
          .andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("NOT_FOUND_YET"));
    }
    @Test
    void portfolioScopeUsesAuthenticatedAccount() throws Exception {
        mvc.perform(get("/api/user/portfolio?userId="+other.getId()).header("Authorization",bearer(ownerToken)))
          .andExpect(status().isOk()).andExpect(jsonPath("$.cash").value("10000"));
        mvc.perform(get("/api/orders")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/user/portfolio")).andExpect(status().isUnauthorized());
    }
    @Test
    void invalidHistoryPageRejected() throws Exception {
        mvc.perform(get("/api/orders?size=101").header("Authorization",bearer(ownerToken))).andExpect(status().isBadRequest());
    }

    @Test
    void anonymousCannotRefreshStocks() throws Exception {
        mvc.perform(post("/api/admin/refresh-stocks")).andExpect(status().isUnauthorized());
        verifyNoInteractions(stockCrawlerService);
    }

    @Test
    void normalUserCannotRefreshStocks() throws Exception {
        mvc.perform(post("/api/admin/refresh-stocks").header("Authorization", bearer(ownerToken)))
                .andExpect(status().isForbidden());
        verifyNoInteractions(stockCrawlerService);
    }

    @Test
    void realSignedTokenWithDatabaseAdminRoleCanRefreshStocks(CapturedOutput output) throws Exception {
        mvc.perform(post("/api/admin/refresh-stocks").header("Authorization", bearer(adminToken)))
                .andExpect(status().isOk());
        verify(stockCrawlerService).crawlAndSaveStocks();
        assertThat(output.getAll()).doesNotContain(adminToken);
    }

    @Test
    void administratorCannotAcquireKisTokenEither() throws Exception {
        mvc.perform(get("/api/test/token")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/test/token").header("Authorization", bearer(ownerToken)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/test/token").header("Authorization", bearer(adminToken)))
                .andExpect(status().isForbidden());
        verifyNoInteractions(kisAuthService);
    }

    @Test
    void removedTokenHandlerIsNotRegistered() throws Exception {
        assertThat(getClass().getClassLoader().getResource(
                "com/lee/AllInOneStocks/controller/TestController.class")).isNull();
    }

    @Test
    void invalidTokenAndTokenForDeletedUserAreUnauthorized() throws Exception {
        mvc.perform(post("/api/admin/refresh-stocks").header("Authorization", "Bearer invalid"))
                .andExpect(status().isUnauthorized());
        String ghost = tokens.createToken("missing@example.test");
        mvc.perform(get("/api/user/me").header("Authorization", bearer(ghost)))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(stockCrawlerService);
    }

    @Test
    void legacyNullRoleCannotBecomeAdministrator() throws Exception {
        User legacy = createUser("legacy@example.test", null);
        mvc.perform(post("/api/admin/refresh-stocks")
                .header("Authorization", bearer(tokens.createToken(legacy.getEmail()))))
                .andExpect(status().isForbidden());
    }

    @Test
    void roleRevocationAppliesToAnAlreadyIssuedToken() throws Exception {
        jdbc.update("update users set role = 'USER' where user_id = ?", admin.getId());
        mvc.perform(post("/api/admin/refresh-stocks").header("Authorization", bearer(adminToken)))
                .andExpect(status().isForbidden());
        verifyNoInteractions(stockCrawlerService);
    }

    @Test
    void registrationCannotSupplyAdminRole() throws Exception {
        mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"signup@example.test\",\"password\":\"test-password\",\"nickname\":\"test\",\"role\":\"ADMIN\"}"))
                .andExpect(status().isOk());
        assertThat(users.findByEmail("signup@example.test").orElseThrow().getRole()).isEqualTo(UserRole.USER);
    }

    @Test
    void invalidSignupDoesNotCreateUser() throws Exception {
        mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"bad\",\"password\":\"\",\"nickname\":\"\"}"))
                .andExpect(status().isBadRequest());
        assertThat(users.count()).isEqualTo(3);
    }

    @Test
    void accountQueryParametersCannotSelectAnotherUsersAssets() throws Exception {
        mvc.perform(get("/api/user/me").param("userId", other.getId().toString())
                .param("accountId", otherAccountId.toString()).header("Authorization", bearer(ownerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(owner.getEmail()))
                .andExpect(jsonPath("$.balance").value(10000))
                .andExpect(jsonPath("$.holdings").isEmpty());
    }

    @Test
    void accountIdAndUserIdInOrderBodyCannotChooseVictim() throws Exception {
        mvc.perform(post("/api/orders/buy").header("Idempotency-Key", java.util.UUID.randomUUID().toString()).header("Authorization", bearer(ownerToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"stockCode\":\"005930\",\"quantity\":1,\"userId\":" + other.getId()
                        + ",\"accountId\":" + otherAccountId + "}"))
                .andExpect(status().isOk());
        assertThat(accounts.findByUserId(owner.getId()).orElseThrow().getBalance()).isEqualTo(8000L);
        assertThat(accounts.findById(otherAccountId).orElseThrow().getBalance()).isEqualTo(90000L);
        assertThat(holdings.findAllByUserId(other.getId())).singleElement()
                .satisfies(h -> assertThat(h.getQuantity()).isEqualTo(7));
        assertThat(holdings.findAllByUserId(owner.getId())).singleElement()
                .satisfies(h -> assertThat(h.getQuantity()).isEqualTo(1));
    }

    @Test
    void cannotSellVictimsHoldingsBySupplyingTheirId() throws Exception {
        mvc.perform(post("/api/orders/sell").header("Idempotency-Key", java.util.UUID.randomUUID().toString()).header("Authorization", bearer(ownerToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"stockCode\":\"005930\",\"quantity\":1,\"userId\":" + other.getId() + "}"))
                .andExpect(status().isBadRequest());
        assertNoOrderChanges();
    }

    @Test
    void thereIsNoIdAddressedAccountReadEndpoint() throws Exception {
        for (String path : new String[]{"/api/accounts/" + otherAccountId, "/api/user/" + other.getId()}) {
            mvc.perform(get(path).header("Authorization", bearer(ownerToken))).andExpect(status().isNotFound());
        }
    }

    @Test
    void anonymousCannotReadAccountOrOrder() throws Exception {
        mvc.perform(get("/api/user/me")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/orders/buy").header("Idempotency-Key", java.util.UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"stockCode\":\"005930\",\"quantity\":1}"))
                .andExpect(status().isUnauthorized());
        assertNoOrderChanges();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "1.5", "1.0", "\"1\"", "2147483648", "null", "true", "[]", "{}"})
    void invalidJsonQuantityIsRejectedBeforeOrderExecution(String quantity) throws Exception {
        for (String side : new String[]{"buy", "sell"}) {
            mvc.perform(post("/api/orders/" + side).header("Idempotency-Key", java.util.UUID.randomUUID().toString()).header("Authorization", bearer(ownerToken))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"stockCode\":\"005930\",\"quantity\":" + quantity + "}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        verifyNoInteractions(stockService);
        assertNoOrderChanges();
    }

    @Test
    void missingQuantityAndInvalidStockCodeAreRejected() throws Exception {
        for (String body : new String[]{"{\"stockCode\":\"005930\"}",
                "{\"stockCode\":\"bad\",\"quantity\":1}", "{\"quantity\":1}"}) {
            mvc.perform(post("/api/orders/buy").header("Idempotency-Key", java.util.UUID.randomUUID().toString()).header("Authorization", bearer(ownerToken))
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(stockService);
        assertNoOrderChanges();
    }

    @Test
    void cursorKeepsOwnerFilterAndStableBoundary() throws Exception {
        var stock = stocks.findById("005930").orElseThrow();
        var side = com.lee.AllInOneStocks.domain.order.OrderType.BUY;
        var filled = com.lee.AllInOneStocks.domain.order.OrderStatus.FILLED;
        java.util.List<Long> mine = new java.util.ArrayList<>();
        for (var user : java.util.List.of(owner, other, owner)) {
            var row = orders.save(com.lee.AllInOneStocks.domain.order.Order.builder().user(user).stock(stock)
                    .type(side).quantity(1).filledQuantity(1).price(2000L).status(filled).build());
            if (user == owner) mine.add(row.getId());
        }
        mvc.perform(get("/api/orders/cursor?type=BUY&size=1").header("Authorization",bearer(ownerToken)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.nextBeforeId").value(mine.get(1)))
                .andExpect(jsonPath("$.content[0].id").value(mine.get(1)));
        mvc.perform(get("/api/orders/cursor?type=BUY&size=1&beforeId="+mine.get(1)).header("Authorization",bearer(ownerToken)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.nextBeforeId").isEmpty())
                .andExpect(jsonPath("$.content[0].id").value(mine.get(0)));
        mvc.perform(get("/api/orders/cursor?type=SELL").header("Authorization",bearer(ownerToken)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content").isEmpty());
    }

    @Test
    void rejectedOrderHasDistinctBusinessCode() throws Exception {
        mvc.perform(post("/api/orders/sell").header("Idempotency-Key","empty-position")
                .header("Authorization",bearer(ownerToken)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"stockCode\":\"005930\",\"quantity\":1}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("ORDER_REJECTED"));
        assertNoOrderChanges();
    }

    @Test
    void removedUserCannotUseAlreadyIssuedToken() throws Exception {
        String issued = tokens.createToken(admin.getEmail());
        users.delete(admin);
        mvc.perform(get("/api/orders").header("Authorization",bearer(issued))).andExpect(status().isUnauthorized());
    }

    @Test
    void expiredAndWrongSignerCannotAuthenticate() {
        var encoder = java.util.Base64.getEncoder();
        var secret = encoder.encodeToString(io.jsonwebtoken.security.Keys.secretKeyFor(io.jsonwebtoken.SignatureAlgorithm.HS256).getEncoded());
        var expired = new JwtTokenProvider(secret,-10000);
        org.assertj.core.api.Assertions.assertThat(expired.verifiedSubject(expired.createToken("example"))).isEmpty();
        org.assertj.core.api.Assertions.assertThat(tokens.verifiedSubject(new JwtTokenProvider(secret,60000).createToken("example"))).isEmpty();
    }

    private User createUser(String email, UserRole role) {
        return users.save(User.builder().email(email).nickname("test").password("unused").role(role).build());
    }

    private String bearer(String token) { return "Bearer " + token; }

    private void assertNoOrderChanges() {
        assertThat(accounts.findByUserId(owner.getId()).orElseThrow().getBalance()).isEqualTo(10000L);
        assertThat(accounts.findById(otherAccountId).orElseThrow().getBalance()).isEqualTo(90000L);
        assertThat(holdings.findAllByUserId(other.getId())).singleElement()
                .satisfies(h -> assertThat(h.getQuantity()).isEqualTo(7));
        assertThat(holdings.findAllByUserId(owner.getId())).isEmpty();
        assertThat(orders.count()).isZero();
    }
}
