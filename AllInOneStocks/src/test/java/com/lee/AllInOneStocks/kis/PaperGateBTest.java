package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.file.*;
import java.time.*;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PaperGateBTest {
    @TempDir Path dir;
    final Instant now=Instant.parse("2026-11-25T01:00:00Z");
    final Clock clock=Clock.fixed(now,ZoneOffset.UTC);
    final KisReadOnlyConfig c=new KisReadOnlyConfig();
    final KisFeed feed=mock(KisFeed.class);
    final JdbcTemplate db=mock(JdbcTemplate.class);
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    final String image="sha256:"+"a".repeat(64),container="a".repeat(12);
    final UUID account=UUID.randomUUID(), server=UUID.randomUUID();
    ObjectNode grant;
    PaperGateB gate;
    @BeforeEach void setup() throws Exception {
        c.enabled=c.gateA=c.gateB=c.websocket=c.plaintext=true; c.key=c.secret="fixture"; c.budget=2;
        c.gateDate="2026-11-25";c.gateSessionId=UUID.randomUUID().toString();c.controlDir=dir.toString();
        var calendar=mock(KrxSessionPolicy.class);when(feed.calendar()).thenReturn(calendar);
        when(calendar.at(anyLong())).thenReturn(KrxSessionPolicy.Session.CONTINUOUS);
        when(feed.scheduleDecision(eq("REAL"),anyLong())).thenReturn(new PaperScheduleChecks.Decision(0,null));
        when(db.queryForObject("SELECT @@server_uuid",String.class)).thenReturn(server.toString());
        when(db.queryForObject("SELECT DATABASE()",String.class)).thenReturn("allinone_demo");
        when(db.queryForObject("SELECT COUNT(*) FROM paper_accounts WHERE account_id=?",Integer.class,account.toString())).thenReturn(1);
        Files.writeString(dir.resolve("mysql.uuid"),server.toString());
        Files.write(dir.resolve("app.jar"),new byte[0]);
        grant=json.createObjectNode().put("id",c.gateSessionId).put("start",now.toString()).put("end",now.plusSeconds(590).toString())
                .put("day",c.gateDate).put("environment","REAL").put("market","KRX").put("symbol","005930")
                .put("policy","QUOTE_SIMULATION").put("container",container).put("image",image)
                .put("jarSha256","e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
                .put("mysqlUuid",server.toString()).put("account",account.toString()).put("rightsScope","LOCAL_DERIVED_FILLS")
                .put("calendarContinuity","REVIEWED_NO_OUTSTANDING_EXTERNAL_CHECK").put("snapshots",1);
        gate=new PaperGateB(clock,dir);
    }
    void arm() throws Exception {
        json.writeValue(dir.resolve("permit").toFile(),grant);
        gate.arm(c,feed,db,json,dir.resolve("permit"),dir.resolve("app.jar"),container,image);
    }
    @AfterEach void stop(){gate.close();}
    @ParameterizedTest @CsvSource({"day,2026-11-26","start,2026-11-25T01:01:00Z","end,2026-11-25T01:00:00Z",
            "end,2026-11-25T01:10:01Z","environment,VIRTUAL","symbol,000660","market,NXT","policy,STRICT_MARKET",
            "rightsScope,UNCONFIRMED","calendarContinuity,UNKNOWN","container,abababababab","image,changed",
            "jarSha256,changed","mysqlUuid,changed","snapshots,2"})
    void mismatchedGrantStaysOff(String field,String value){grant.put(field,value);
        assertThatThrownBy(this::arm).isInstanceOf(Exception.class);assertThat(gate.active()).isFalse();}
    @Test void absentAndDefaultDeny(){assertThat(gate.active()).isFalse();c.gateB=false;
        assertThatThrownBy(this::arm).isInstanceOf(Exception.class);verifyNoInteractions(db);}
    @Test void pendingOrConflictCannotArm(){when(feed.scheduleDecision(eq("REAL"),anyLong()))
            .thenReturn(new PaperScheduleChecks.Decision(1,"CHECK_PENDING"));
        assertThatThrownBy(this::arm).isInstanceOf(Exception.class);assertThat(gate.active()).isFalse();}
    @Test void revokedPermitAndRestartCannotResume() throws Exception {
        arm();assertThat(gate.allowsAccount(account.toString())).isTrue();assertThat(gate.allowsAccount("other")).isFalse();
        Files.createFile(dir.resolve("stop-"+c.gateSessionId));assertThat(gate.active()).isFalse();
        gate.close();gate=new PaperGateB(clock,dir);
        assertThatThrownBy(this::arm).isInstanceOf(FileAlreadyExistsException.class);assertThat(gate.active()).isFalse();
    }
    @Test void parallelProcessCannotClaimAnotherPermit() throws Exception {
        arm();var first=gate;
        try {gate=new PaperGateB(clock,dir);c.gateSessionId=UUID.randomUUID().toString();grant.put("id",c.gateSessionId);
            assertThatThrownBy(this::arm).isInstanceOf(java.nio.channels.OverlappingFileLockException.class);
            assertThat(gate.active()).isFalse();}finally{first.close();}
    }
    @Test void missingGrantPreventsPhysicalRequest(){
        var wire=mock(KisTransport.Wire.class);var t=new KisTransport(c,json,wire,clock);
        assertThatThrownBy(()->t.call(KisTransport.Operation.TOKEN,java.util.Map.of(),java.util.Map.of(),null))
                .hasMessage("SESSION_ENDED");verifyNoInteractions(wire);
    }
    void multiScope() {
        c.gateA=c.gateB=false;
        c.multiExecution=c.multiSymbol=true;
        c.reviewSymbols="005930,000660";
        c.budget=4;
        grant.put("symbol","MULTI_KRX").put("snapshots",2);
        var envelope=json.createObjectNode().put("quantity",1).put("maxFills",2);
        envelope.set("session",grant);
        var directions=envelope.putObject("directions");
        directions.putArray("005930").add("BUY").add("SELL");
        directions.putArray("000660").add("BUY");
        grant=envelope;
    }

    @Test void boundedAccountSymbolSideQuantityAndGlobalCap() throws Exception {
        multiScope();arm();
        when(db.queryForObject("SELECT COUNT(*) FROM paper_fills WHERE account_id=? AND generation=?",Integer.class,account.toString(),"g1")).thenReturn(0);
        when(db.queryForObject("SELECT COUNT(*) FROM paper_fills WHERE account_id=? AND generation=? AND symbol=? AND side=?",Integer.class,account.toString(),"g1","005930","BUY")).thenReturn(0);
        when(db.queryForObject("SELECT COUNT(*) FROM paper_fills WHERE account_id=? AND generation=? AND symbol=? AND side=?",Integer.class,account.toString(),"g1","005930","SELL")).thenReturn(0);
        assertThat(gate.permits("005930","g1")).isFalse();
        gate.connection("g1");
        assertThat(gate.orderAllowed(account.toString(),"005930","BUY",1,"g1",db)).isTrue();
        assertThat(gate.orderAllowed("other","005930","BUY",1,"g1",db)).isFalse();
        assertThat(gate.orderAllowed(account.toString(),"000660","SELL",1,"g1",db)).isFalse();
        assertThat(gate.orderAllowed(account.toString(),"000660","BUY",2,"g1",db)).isFalse();
        assertThat(gate.permits("000001","g1")).isFalse();
        when(db.queryForObject("SELECT COUNT(*) FROM paper_fills WHERE account_id=? AND generation=?",Integer.class,account.toString(),"g1")).thenReturn(2);
        assertThat(gate.orderAllowed(account.toString(),"005930","SELL",1,"g1",db)).isFalse();
        gate.connection("");
        gate.connection("g2");
        assertThat(gate.active()).isFalse();
    }

    @ParameterizedTest @CsvSource({"quantity,2","maxFills,4","unexpected,1"})
    void widenedPermitNeverArms(String field,int value) {
        multiScope();grant.put(field,value);
        assertThatThrownBy(this::arm).isInstanceOf(Exception.class);
        assertThat(gate.active()).isFalse();
    }

    @Test void multiPermitEndsAtExclusiveDeadline() throws Exception {
        var advancing=mock(Clock.class);
        when(advancing.withZone(any())).thenReturn(clock);
        when(advancing.instant()).thenReturn(now);
        gate=new PaperGateB(advancing,dir);
        multiScope();arm();gate.connection("g1");
        when(advancing.instant()).thenReturn(now.plusSeconds(590));
        assertThat(gate.permits("005930","g1")).isFalse();
        when(advancing.instant()).thenReturn(now);
        assertThat(gate.active()).isFalse();
    }
}
