package com.lee.AllInOneStocks.paper;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lee.AllInOneStocks.kis.*;
import com.lee.AllInOneStocks.kis.KisPriceContract.Side;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import java.time.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PaperContractTest {
    private final ObjectMapper json = Jackson2ObjectMapperBuilder.json().build();
    private static final LocalDate DAY = LocalDate.of(2026, 11, 25);
    private static final long NOW = DAY.atTime(10,0).atZone(ZoneId.of("Asia/Seoul")).toInstant().toEpochMilli();

    @ParameterizedTest @ValueSource(strings={"BUY","SELL"})
    void acceptsNamedSide(String side) throws Exception {
        assertThat(json.readValue("{\"side\":\"" + side + "\"}", PaperController.Request.class).side().name()).isEqualTo(side);
    }

    @ParameterizedTest @ValueSource(strings={"0","1","-1","2","0.0","\"0\"","\"1\"","\"buy\"","\"Sell\"","\" BUY \"",
            "\"UNKNOWN\"","\"\"","null","true","false","[]","{}"})
    void rejectsNoncanonicalSide(String literal) {
        assertThatThrownBy(() -> json.readValue("{\"side\":" + literal + "}", PaperController.Request.class))
                .isInstanceOf(JsonProcessingException.class);
    }

    private PaperMarket policy(String state, long updated, String generation, String authority) {
        var feed = mock(KisFeed.class);
        var candidate = new KisPriceContract.Candidate("005930",Side.BUY,70000L,100L,"SYNTHETIC","SYNTHETIC",
                "KRX","epoch",1,NOW,NOW,NOW+20000,KrxSessionPolicy.Session.CONTINUOUS,KisPriceContract.Reason.AVAILABLE);
        when(feed.candidate("005930",Side.BUY)).thenReturn(candidate);
        when(feed.scheduleDecision(anyString(),anyLong())).thenReturn(new PaperScheduleChecks.Decision(0,null));
        return new PaperMarket(feed) {
            protected long now(){return NOW;}
            protected boolean executionApproved(){return true;}
            protected SessionEvidence evidence(){return new SessionEvidence(state,authority,DAY,updated,generation);}
        };
    }

    @ParameterizedTest @NullAndEmptySource @ValueSource(strings={"VI","AVAILABLE","UNKNOWN","unrecognized","HOLIDAY",
            "CLOSED","OPENING_AUCTION","CLOSING_AUCTION","HALTED","UNKNOWN_DAY"})
    void onlyExplicitContinuousNoViEvidenceCanAuthorize(String state) {
        var quote = policy(state,NOW,"epoch","test-calendar").quote(Side.BUY);
        assertThat(quote.available()).isFalse();
        assertThat(quote.decision()).isNotEqualTo("AVAILABLE");
    }

    @ParameterizedTest @CsvSource({"-20001,epoch,test-calendar,false","2001,epoch,test-calendar,false",
            "0,old,test-calendar,false","0,epoch,UNVERIFIED,false","0,epoch,test-calendar,true"})
    void evidenceMustBeCurrent(long offset,String generation,String authority,boolean expected) {
        assertThat(policy("CONTINUOUS_NO_VI",NOW+offset,generation,authority).quote(Side.BUY).available()).isEqualTo(expected);
    }
}
