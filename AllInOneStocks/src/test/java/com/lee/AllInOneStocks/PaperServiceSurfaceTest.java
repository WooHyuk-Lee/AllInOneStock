package com.lee.AllInOneStocks;

import com.lee.AllInOneStocks.support.IsolatedApplicationTest;
import com.lee.AllInOneStocks.global.jwt.JwtTokenProvider;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@TestPropertySource(properties="service.surface=PAPER")
class PaperServiceSurfaceTest extends IsolatedApplicationTest {
    @Autowired MockMvc mvc;
    @Autowired JwtTokenProvider jwt;

    @Test void guestUsesServerSelectedPaperEvenWithClientModeHint() throws Exception {
        mvc.perform(get("/api/service").param("mode","DEMO")).andExpect(status().isOk())
            .andExpect(jsonPath("$.mode").value("PAPER")).andExpect(jsonPath("$.source").value("KIS"));
        mvc.perform(get("/api/service/market").param("symbol","000660")).andExpect(status().isNotFound());
    }

    @Test void signupDoesNotOpenEitherLedgerAndLegacyLookupCannotTrade() throws Exception {
        var email = "surface@example.invalid";
        mvc.perform(post("/api/auth/signup").contentType("application/json")
            .content("{\"email\":\"surface@example.invalid\",\"password\":\"Test-fixture-123!\",\"nickname\":\"fixture\"}"))
            .andExpect(status().isOk());
        assertThat(accounts.count()).isZero();
        String bearer = "Bearer "+jwt.createToken(email);
        mvc.perform(get("/api/paper/account")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/orders/recovery-scope").header("Authorization",bearer)).andExpect(status().isNotFound());
        mvc.perform(get("/api/orders/by-key").param("key","previous").header("Authorization",bearer))
            .andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("NOT_FOUND_YET"));
        for (String path : new String[]{"/api/orders/buy","/api/orders/sell"})
            mvc.perform(post(path).header("Authorization",bearer)).andExpect(status().isForbidden());
        for (String path : new String[]{"/api/user/portfolio","/api/stocks","/api/market/chart","/api/market/kis/status"})
            mvc.perform(get(path).header("Authorization",bearer)).andExpect(status().isForbidden());
    }
}
