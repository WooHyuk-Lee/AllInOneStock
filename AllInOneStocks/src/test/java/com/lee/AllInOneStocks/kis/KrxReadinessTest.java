package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class KrxReadinessTest {
    private final ObjectMapper json = new ObjectMapper();
    private static final LocalDate DATE = LocalDate.of(2026,11,19);
    private static final long NOW = DATE.atTime(11,0).atZone(KisBars.SEOUL).toInstant().toEpochMilli();
    private ObjectNode review() {
        return json.createObjectNode().put("market","KRX").put("source","https://kind.krx.co.kr/notice/test")
                .put("bass_dt","20261119").put("opnd_yn","Y").put("auction","09:30").put("continuous","10:00")
                .put("closing","16:20").put("end","16:30").put("reviewedAt","2026-11-18T23:00:00Z")
                .put("expiresAt","2026-11-19T08:00:00Z");
    }

    @ParameterizedTest @CsvSource({"09:29,PRE_OPEN","09:30,OPENING_AUCTION","10:00,CONTINUOUS",
            "16:19,CONTINUOUS","16:20,CLOSING_AUCTION","16:30,CLOSED","17:00,UNKNOWN_DAY","07:59,UNKNOWN_DAY"})
    void specialScheduleFromExternalInput(String hour,KrxSessionPolicy.Session expected,@TempDir Path dir) throws Exception {
        Path path=dir.resolve("day.json"); json.writeValue(path.toFile(),review());
        var calendar=new KrxSessionPolicy(path.toString());
        assertThat(calendar.at(DATE.atTime(LocalTime.parse(hour)).atZone(KisBars.SEOUL).toInstant().toEpochMilli())).isEqualTo(expected);
        assertThat(calendar.at(NOW+86400000)).isEqualTo(KrxSessionPolicy.Session.UNKNOWN_DAY);
    }

    @ParameterizedTest @CsvSource({"source,https://krx.co.kr.invalid/x","market,NXT","opnd_yn,U","end,09:00",
            "expiresAt,2026-11-22T00:00:00Z","reviewedAt,2026-11-20T00:00:00Z"})
    void unverifiedReviewStaysUnknown(String key,String value,@TempDir Path dir) throws Exception {
        var path=dir.resolve("day.json");json.writeValue(path.toFile(),review().put(key,value));
        assertThat(new KrxSessionPolicy(path.toString()).at(NOW)).isEqualTo(KrxSessionPolicy.Session.UNKNOWN_DAY);
    }

    @Test void holidayHasNoTradingIntervals(@TempDir Path dir) throws Exception {
        var closed=review().put("opnd_yn","N");closed.remove(List.of("auction","continuous","closing","end"));
        var path=dir.resolve("day.json"); json.writeValue(path.toFile(),closed);
        assertThat(new KrxSessionPolicy(path.toString()).at(NOW)).isEqualTo(KrxSessionPolicy.Session.HOLIDAY);
    }

    @Test void openingFlagOnlyForExactDateAndSuccessfulPage() {
        var page=json.createObjectNode().put("rt_cd","0");
        var rows=page.putArray("output");var row=rows.addObject().put("bass_dt","20261119").put("bzdy_yn","Y").put("opnd_yn","N");
        assertThat(KisStatusContracts.openingDay(page,DATE)).contains(false);
        assertThat(KisStatusContracts.openingDay(page,DATE.plusDays(1))).isEmpty();
        row.remove("opnd_yn");assertThatThrownBy(()->KisStatusContracts.openingDay(page,DATE)).isInstanceOf(IllegalArgumentException.class);
        row.put("opnd_yn","Y");rows.add(row.deepCopy());
        assertThatThrownBy(()->KisStatusContracts.openingDay(page,DATE)).isInstanceOf(IllegalArgumentException.class);
        page.put("rt_cd","1");assertThatThrownBy(()->KisStatusContracts.openingDay(page,DATE)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void historicalReleaseIsOnlyAHistoricalObservation() {
        var page=json.createObjectNode().put("rt_cd","0");var rows=page.putArray("output");
        assertThat(KisStatusContracts.viHistory(page,DATE,"005930")).isEmpty();
        var row=rows.addObject().put("mksc_shrn_iscd","005930").put("bsop_date","20261119")
                .put("cntg_vi_hour","103045").put("vi_cls_code","unmapped");
        assertThat(KisStatusContracts.viHistory(page,DATE,"005930").get(0).released()).isEmpty();
        row.put("vi_cncl_hour","103245");
        assertThat(KisStatusContracts.viHistory(page,DATE,"005930").get(0).released()).contains(LocalTime.of(10,32,45));
        row.put("mksc_shrn_iscd","000660");assertThatThrownBy(()->KisStatusContracts.viHistory(page,DATE,"005930")).isInstanceOf(IllegalArgumentException.class);
    }

    private KisFeed.State feed(String generation,String halt) {
        var trade=new KisFeed.Snapshot("005930","KIS","SYNTHETIC",generation,2,NOW,NOW,100,10,halt,Map.of());
        return new KisFeed.State("005930","SYNTHETIC",generation,2,"CONNECTED",Set.of("H0STCNT0","H0STASP0"),
                trade,null,"FRESH","NO_DATA","OBSERVED_PARTIAL",KrxSessionPolicy.Session.CONTINUOUS);
    }

    @ParameterizedTest @CsvSource({"CONTINUOUS,CLEAR,RELEASED,OPEN,current,0,CONTINUOUS_NO_VI",
            "CONTINUOUS,CLEAR,ACTIVE,OPEN,current,0,VI","CONTINUOUS,CLEAR,UNKNOWN,OPEN,current,0,UNKNOWN",
            "CONTINUOUS,HALTED,RELEASED,OPEN,current,0,HALTED","CONTINUOUS,CLEAR,RELEASED,HALTED,current,0,HALTED",
            "UNKNOWN,CLEAR,RELEASED,OPEN,current,0,UNKNOWN","AUCTION,CLEAR,RELEASED,OPEN,current,0,UNKNOWN",
            "CONTINUOUS,CLEAR,RELEASED,OPEN,retired,0,UNKNOWN","CONTINUOUS,CLEAR,RELEASED,OPEN,current,-20001,UNKNOWN",
            "CONTINUOUS,CLEAR,RELEASED,OPEN,current,2001,UNKNOWN"})
    void independentEvidence(KrxMarketEvidence.Phase phase,KrxMarketEvidence.Halt halt,KrxMarketEvidence.Vi vi,
                             String tradeHalt,String epoch,long delta,String expected) {
        var signal=new KrxMarketEvidence.Observation(KrxMarketEvidence.Origin.SYNTHETIC,"SYNTHETIC","KRX","005930",
                epoch,NOW+delta,NOW,phase,halt,vi);
        assertThat(KrxMarketEvidence.assess(feed("current",tradeHalt),signal,NOW)).isEqualTo(expected);
    }

    @Test void rawVendorCodesAndReceiptDoNotProveARelease() {
        var status=KrxMarketEvidence.MarketEvent.decode("005930^N^^?^?^^^?^?^^?".split("\\^",-1));
        var signal=status.observed("REAL","current",NOW);
        assertThat(signal.vi()).isEqualTo(KrxMarketEvidence.Vi.UNKNOWN);
        assertThat(signal.sourceTime()).isNull();
        assertThat(signal.receivedAt()).isEqualTo(NOW);
        assertThatThrownBy(()->KrxMarketEvidence.MarketEvent.decode(new String[1])).isInstanceOf(IllegalArgumentException.class);
    }
}
