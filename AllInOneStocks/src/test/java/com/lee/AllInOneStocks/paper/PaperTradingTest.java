package com.lee.AllInOneStocks.paper;

import com.lee.AllInOneStocks.domain.user.User;
import com.lee.AllInOneStocks.kis.*;
import com.lee.AllInOneStocks.kis.KisPriceContract.Side;
import com.lee.AllInOneStocks.support.IsolatedApplicationTest;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@Sql({"/db/migration/V3__paper_ledger.sql","/db/migration/V4__paper_quote_policy.sql","/paper_positions_test.sql"})
@Sql(statements={"DROP TABLE paper_positions","DROP TABLE stock_catalog","DROP TABLE stock_catalog_state","DROP TABLE paper_quote_sessions","DROP TABLE paper_fills","DROP TABLE paper_accounts"},executionPhase=Sql.ExecutionPhase.AFTER_TEST_METHOD)
class PaperTradingTest extends IsolatedApplicationTest {
    @Autowired PaperTrading trading;
    @MockitoBean PaperMarket market;
    String email="paper@example.test",id;
    @BeforeEach void createAccount() {
        users.save(User.builder().email(email).nickname("Fixture").password("unused").build());
        id=trading.issue(email);
        var candidate=new KisPriceContract.Candidate("005930",Side.BUY,70000L,100L,"SYNTHETIC","SYNTHETIC",
                "KRX","fixture",1,100L,101L,20100L,KrxSessionPolicy.Session.CONTINUOUS,KisPriceContract.Reason.AVAILABLE);
        when(market.authority("005930")).thenReturn(market);
        when(market.quote(Side.BUY)).thenReturn(new PaperMarket.Quote(candidate,"SYNTHETIC",true,"AVAILABLE",null,102,PaperMarket.Policy.STRICT_MARKET,
                new PaperMarket.Facts("CONTINUOUS","CLEAR","RELEASED")));
        when(market.valuation()).thenReturn(new KisPriceContract.Valuation("005930",null,"SYNTHETIC","SYNTHETIC",
                null,null,null,"UNAVAILABLE"));
    }
    @Test void accountAndOrderReplayAreIndependentOfCurrentQuote() {
        assertThat(trading.issue(email)).isEqualTo(id);
        var first=trading.execute(email,id,"key","005930",Side.BUY,100);
        reset(market);
        assertThat(trading.execute(email,id,"key","005930",Side.BUY,100)).isEqualTo(first);
        assertThatThrownBy(()->trading.execute(email,id,"key","005930",Side.BUY,99)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        verifyNoInteractions(market);
        assertThat(trading.lookup(email,id,"other")).isNull();
    }
    @Test void usableProviderPriceAloneCannotAuthorizeOrExposeRealPaperExecution() {
        var feed=mock(KisFeed.class);
        var realCandidate=new KisPriceContract.Candidate("005930",Side.BUY,70000L,100L,"KIS","REAL",
                "KRX","real-session-fixture",1,100L,101L,20100L,KrxSessionPolicy.Session.CONTINUOUS,KisPriceContract.Reason.AVAILABLE);
        when(feed.candidate("005930",Side.BUY)).thenReturn(realCandidate);
        var packagedMarket=new PaperMarket(feed);
        var view=new PaperController(trading,packagedMarket).quote(Side.BUY);
        assertThat(view.decision()).isEqualTo("PAPER_NOT_AUTHORIZED");
        assertThat(view.candidate().price()).isNull();
        assertThat(view.candidate().availableQuantity()).isNull();
        assertThat(packagedMarket.valuation().price()).isNull();
    }
    @Test void noValuationLeavesHoldingsAndCashVisible() {
        trading.execute(email,id,"key","005930",Side.BUY,2);
        var p=trading.portfolio(email);
        assertThat(p.cash()).isEqualTo("49860000");assertThat(p.cost()).isEqualTo("140000");
        assertThat(p.totalAssets()).isNull();assertThat(p.returnPercent()).isNull();
        assertThat(p.unrealized()).isNull();
    }
    @Test void conflictingOwnerAndInsufficientSizeLeaveAssetsUntouched() {
        assertThatThrownBy(()->trading.execute("other@example.test",id,"key","005930",Side.BUY,1))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThatThrownBy(()->trading.execute(email,id,"key","005930",Side.BUY,101))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(trading.history(email,id,0)).isEmpty();
        assertThat(trading.portfolio(email).cash()).isEqualTo("50000000");
    }
    @Test void secondSymbolUsesOwnPositionAndAccountKeyScope() {
        var second = mock(PaperMarket.class);
        when(market.authority("000660")).thenReturn(second);
        var c=new KisPriceContract.Candidate("000660",Side.BUY,3000L,20L,"SYNTHETIC","SYNTHETIC","KRX",
                "g2",2,1L,1L,20001L,KrxSessionPolicy.Session.CONTINUOUS,KisPriceContract.Reason.AVAILABLE);
        when(second.quote(Side.BUY)).thenReturn(new PaperMarket.Quote(c,"SYNTHETIC",true,"AVAILABLE",null,2,
                PaperMarket.Policy.STRICT_MARKET,new PaperMarket.Facts("CONTINUOUS","CLEAR","RELEASED")));
        trading.execute(email,id,"first","005930",Side.BUY,1);
        var fill=trading.execute(email,id,"second","000660",Side.BUY,2);
        assertThat(fill.gross()).isEqualTo("6000");
        var portfolio=trading.portfolio(email);
        assertThat(portfolio.positions()).extracting(PaperTrading.Position::symbol).containsExactly("000660","005930");
        assertThat(portfolio.cash()).isEqualTo("49924000");
        assertThat(portfolio.totals().cost()).isEqualTo("76000");
        assertThat(portfolio.totalAssets()).isNull();
        reset(market);
        assertThat(trading.execute(email,id,"second","000660",Side.BUY,2)).isEqualTo(fill);
        assertThatThrownBy(()->trading.execute(email,id,"second","005930",Side.BUY,2))
                .hasMessageContaining("IDEMPOTENCY_KEY_CONFLICT");
        verifyNoInteractions(market);
    }
    @Test void wrongSymbolFromFinancialFeedRollsBack() {
        when(market.authority("000660")).thenReturn(market);
        assertThatThrownBy(()->trading.execute(email,id,"mixed","000660",Side.BUY,1)).hasMessageContaining("QUOTE_MISMATCH");
        assertThat(trading.portfolio(email).positions()).isEmpty();
        assertThat(trading.history(email,id,0)).isEmpty();
    }
}
