package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;

class ContinuousPaperTest {
    @TempDir Path root;
    static final LocalDate FRI=LocalDate.parse("2026-12-11"),MON=FRI.plusDays(3);
    static final String SEAL="d".repeat(64), HEADER="https://apiportal.koreainvestment.com/notice/example";
    static final Map<String,Integer> CAPS=Map.of("TOKEN",3,"APPROVAL",3,"REST",40,"CONNECT",4,"REGISTER",24);
    static final ObjectMapper JSON=ContinuousPaper.reader(new ObjectMapper());
    static final class Time extends Clock {
        volatile Instant instant=MON.atTime(9,5).atZone(KisBars.SEOUL).toInstant();
        public ZoneId getZone(){return KisBars.SEOUL;}
        public Clock withZone(ZoneId zone){return Clock.fixed(instant,zone);}
        public Instant instant(){return instant;}
    }
    static ContinuousPaper.Day plan(LocalDate day,String previous){
        var use=new HashMap<String,Integer>();var last=new HashMap<String,Long>();
        for(String k:CAPS.keySet()){use.put(k,0);last.put(k,0L);}
        return new ContinuousPaper.Day(day,SEAL,previous,HEADER,true,true,day.atStartOfDay(KisBars.SEOUL).toInstant(),
                day.plusDays(1).atStartOfDay(KisBars.SEOUL).toInstant(),CAPS,CAPS,use,last,1000,60000);
    }
    static String seed(JdbcTemplate db,Path root) throws Exception {
        var material=new StringBuilder();
        for(String k:new TreeSet<>(CAPS.keySet())){
            long last=FRI.atTime(15,0).atZone(KisBars.SEOUL).toInstant().toEpochMilli();
            db.update("INSERT INTO paper_provider_budget VALUES(?,?,?,?,?)",FRI,k,CAPS.get(k),1,last);
            material.append(FRI+"|"+k+"|"+CAPS.get(k)+"|1|"+last+"\n");
        }
        String hash=ContinuousPaper.hash(material.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        Files.writeString(root.resolve("final-budget.sha256"),hash);
        return hash;
    }
    JdbcTemplate db;String original;Time clock=new Time();
    KrxSessionPolicy calendar=new KrxSessionPolicy(Map.of(MON,KrxSessionPolicy.Day.regular(),FRI.plusDays(1),KrxSessionPolicy.Day.holiday()));
    ContinuousPaper service(){return new ContinuousPaper(root,root,SEAL,"anchor",clock,db,calendar,JSON);}
    void write(LocalDate date) throws Exception{
        JSON.writeValue(root.resolve("usage-"+date+".json").toFile(),plan(date,original));
    }
    @BeforeEach void fixture() throws Exception {
        db=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa",""));
        db.execute("CREATE TABLE paper_provider_budget(trade_day DATE,operation VARCHAR(16),approved_limit INT,used_count INT,last_attempt BIGINT,PRIMARY KEY(trade_day,operation))");
        original=seed(db,root);
    }
    @Test void rolloverIsIdempotentAcrossConcurrentReadersAndRestart() throws Exception {
        write(MON);var service=service();
        var pool=Executors.newFixedThreadPool(8);
        try {
            var calls=pool.invokeAll(Collections.nCopies(32,(Callable<Boolean>)service::available));
            for(var result:calls)assertThat(result.get()).isTrue();
        } finally {pool.shutdownNow();}
        service.reserve("TOKEN");
        var restarted=service();
        assertThat(restarted.available()).isTrue();
        assertThatThrownBy(()->restarted.reserve("TOKEN")).hasMessageContaining("DAY_RATE_LIMIT");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM paper_provider_budget",Long.class)).isEqualTo(10);
        assertThat(db.queryForObject("SELECT SUM(used_count) FROM paper_provider_budget WHERE trade_day=?",Integer.class,FRI)).isEqualTo(5);
    }
    @Test void failedMiddleInsertRollsBackAndSameReviewCanRetry() throws Exception {
        write(MON);
        db.execute("ALTER TABLE paper_provider_budget ADD CONSTRAINT fault CHECK(trade_day<DATE '2026-12-14' OR operation<>'REGISTER')");
        assertThat(service().available()).isFalse();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM paper_provider_budget",Integer.class)).isEqualTo(5);
        assertThat(Files.readString(root.resolve("final-budget.sha256"))).isEqualTo(original);
        db.execute("ALTER TABLE paper_provider_budget DROP CONSTRAINT fault");
        assertThat(service().available()).isTrue();
    }
    @Test void crashBetweenSqlCommitAndPublicationOrBeforeCommit() throws Exception {
        write(MON);assertThat(service().available()).isTrue();
        Path tip=root.resolve("final-budget.sha256"),pending=root.resolve("final-budget.pending");
        String committed=Files.readString(tip);
        Files.writeString(pending,committed);Files.writeString(tip,original);
        assertThat(service().available()).isTrue();assertThat(Files.readString(tip)).isEqualTo(committed);
        Files.writeString(pending,"c".repeat(64));
        assertThat(service().available()).isTrue();assertThat(Files.exists(pending)).isFalse();
        Files.writeString(pending,"c".repeat(64));Files.writeString(tip,original);
        assertThat(service().available()).isFalse();assertThat(Files.exists(pending)).isTrue();
    }
    @Test void expiredUnknownAndReplacedReviewFailClosed() throws Exception {
        var service=service();assertThat(service.available()).isFalse();
        write(MON);clock.instant=clock.instant.plusSeconds(6);
        assertThat(service.marketOpen()).isTrue();service.connection("first");assertThat(service.permits("first")).isTrue();
        service.connection("");assertThat(service.permits("first")).isFalse();service.connection("second");
        assertThat(service.permits("first")).isFalse();assertThat(service.permits("second")).isTrue();
        clock.instant=MON.atTime(15,30).atZone(KisBars.SEOUL).toInstant();
        assertThat(service.marketOpen()).isFalse();assertThat(service.permits("second")).isFalse();
        assertThat(service.available()).isTrue();
        Files.writeString(root.resolve("usage-"+MON+".json")," ",StandardOpenOption.APPEND);
        assertThat(service().available()).isFalse();
        clock.instant=clock.instant.plus(Duration.ofDays(1));assertThat(service.available()).isFalse();
    }
    @Test void holidayUsesOnlyExplicitReadBudgetAndNoSocket() throws Exception {
        var sat=FRI.plusDays(1);clock.instant=sat.atTime(10,0).atZone(KisBars.SEOUL).toInstant();
        write(sat);var svc=service();assertThat(svc.available()).isTrue();assertThat(svc.marketOpen()).isFalse();
        assertThatThrownBy(()->svc.reserve("CONNECT")).hasMessageContaining("UNAVAILABLE");
        svc.reserve("REST");svc.connection("closed");assertThat(svc.permits("closed")).isFalse();
    }
    @Test void budgetDamageOrRetiredBindingRevokesAnAlreadyConnectedWriter() throws Exception {
        write(MON);var svc=service();svc.connection("current");assertThat(svc.orderAllowed("user","current")).isTrue();
        db.update("UPDATE paper_provider_budget SET used_count=used_count+1 WHERE trade_day=? AND operation='REGISTER'",MON);
        assertThat(svc.orderAllowed("user","current")).isFalse();assertThat(svc.permits("current")).isFalse();
        Files.writeString(root.resolve("final-transfer.sealed"),"retired");
        assertThat(service().available()).isFalse();
    }
    @Test void changedCapsOrUsageCannotBeSilentlyAccepted() throws Exception {
        var json=JSON.valueToTree(plan(MON,original));
        ((com.fasterxml.jackson.databind.node.ObjectNode)json.get("accountRemaining")).put("REST",1);
        JSON.writeValue(root.resolve("usage-"+MON+".json").toFile(),json);
        assertThat(service().available()).isFalse();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM paper_provider_budget",Integer.class)).isEqualTo(5);
    }
    @Test void authCooldownCarriesAcrossTheWeekendForBothIssuers() throws Exception {
        var raw=JSON.valueToTree(plan(MON,original));
        ((com.fasterxml.jackson.databind.node.ObjectNode)raw).put("authCooldownMillis",Math.toIntExact(Duration.ofDays(4).toMillis()));
        JSON.writeValue(root.resolve("usage-"+MON+".json").toFile(),raw);
        var opened=service();
        for(String kind:List.of("TOKEN","APPROVAL"))
            assertThatThrownBy(()->opened.reserve(kind)).hasMessage("DAY_RATE_LIMIT");
        assertThat(opened.available()).isTrue();
        assertThat(db.queryForObject("SELECT SUM(used_count) FROM paper_provider_budget WHERE trade_day=?",Integer.class,MON)).isZero();
    }
    @Test void rollingCalendarUsesOnlyTheReviewedDateIncludingSpecialSessions() throws Exception {
        var policy=new KrxSessionPolicy(root.toString());
        String row="{\"market\":\"KRX\",\"source\":\"https://global.krx.co.kr/calendar\",\"bass_dt\":\"20261214\","
                +"\"opnd_yn\":\"Y\",\"auction\":\"09:30\",\"continuous\":\"10:00\",\"closing\":\"16:20\",\"end\":\"16:30\","
                +"\"reviewedAt\":\"2026-12-13T15:00:00Z\",\"expiresAt\":\"2026-12-14T15:00:00Z\"}";
        Files.writeString(root.resolve(MON+".json"),row);
        for(var entry:Map.of(9,KrxSessionPolicy.Session.PRE_OPEN,10,KrxSessionPolicy.Session.CONTINUOUS,17,KrxSessionPolicy.Session.CLOSED).entrySet())
            assertThat(policy.at(MON.atTime(entry.getKey(),5).atZone(KisBars.SEOUL).toInstant().toEpochMilli())).isEqualTo(entry.getValue());
        assertThat(policy.at(MON.plusDays(1).atTime(10,0).atZone(KisBars.SEOUL).toInstant().toEpochMilli())).isEqualTo(KrxSessionPolicy.Session.UNKNOWN_DAY);
    }
    @Test void afterHoursChartUsesReadOnlyTransportAndNoSnapshotOrSocket() {
        var cfg=new KisReadOnlyConfig();cfg.continuousPaper=cfg.dayOperation=cfg.quoteContinuity=cfg.multiExecution=true;
        cfg.enabled=cfg.websocket=cfg.plaintext=cfg.multiSymbol=true;cfg.reviewSymbols="005930,000660";cfg.key=cfg.secret="fixture";
        var gate=org.mockito.Mockito.mock(PaperGateB.class);
        org.mockito.Mockito.when(gate.active()).thenReturn(true);
        org.mockito.Mockito.when(gate.spacing()).thenReturn(1000);
        var wire=new java.util.concurrent.atomic.AtomicInteger();
        var transport=new KisTransport(cfg,JSON,(uri,method,headers,body)->{
            assertThat(uri.getPath()).isEqualTo(KisTransport.Operation.DAILY.path);wire.incrementAndGet();
            return new KisTransport.Reply(200,"{\"rt_cd\":\"0\",\"output2\":[]}".getBytes());
        },clock,gate);
        var auth=org.mockito.Mockito.mock(com.lee.AllInOneStocks.service.KisAuthService.class);
        org.mockito.Mockito.when(auth.getAccessToken()).thenReturn("fixture");
        var provider=new KisReadOnlyProvider(transport,auth,cfg,clock);
        try{
            for(int i=0;i<2;i++)assertThat(provider.detail("005930","KOSPI","1d"))
                    .containsEntry("status","EMPTY").containsEntry("provider","KIS_REAL");
            assertThatThrownBy(()->provider.detail("005930","KOSPI","snapshot")).hasMessage("OUTSIDE_CONTINUOUS_SESSION");
            org.mockito.Mockito.verify(auth).getAccessToken();assertThat(wire.get()).isOne();
            org.mockito.Mockito.verify(gate).reserve("REST");
        }finally{provider.closeReads();transport.close();}
    }
    @Test void anInterruptedRestrictionWriterRetainsVetoAndRecordsUnknownGap() throws Exception {
        db.execute("CREATE TABLE paper_fills(symbol VARCHAR(6))");
        db.execute("CREATE TABLE paper_restriction_events(environment VARCHAR(16),symbol VARCHAR(6),revision BIGINT,restriction_mask INT,generation VARCHAR(64),observed_at BIGINT,evidence_at BIGINT,digest CHAR(64),PRIMARY KEY(environment,symbol,revision))");
        var originalJournal=new RestrictionJournal(db,root,"REAL","000660",true,1);
        originalJournal.veto(RestrictionJournal.VI,"previous",2,2);originalJournal.close();
        Files.createFile(root.resolve("restrictions-REAL-000660.sha256.open"));
        var restarted=new RestrictionJournal(db,root,"REAL","000660",false,100,true);
        try {
            assertThat(restarted.denial()).isEqualTo("VI");
            assertThat(db.queryForObject("SELECT restriction_mask FROM paper_restriction_events ORDER BY revision DESC LIMIT 1",Integer.class))
                    .isEqualTo(RestrictionJournal.VI|RestrictionJournal.UNRESOLVED);
            restarted.released("current",101,90);
            assertThat(restarted.denial()).isEqualTo("VI");
        } finally {restarted.close();}
    }
    @Test void serviceAcquiresANewApprovalOnlyAfterInvalidation(){
        var cfg=new KisReadOnlyConfig();
        cfg.enabled=cfg.websocket=cfg.plaintext=cfg.multiSymbol=cfg.multiExecution=cfg.quoteContinuity=cfg.dayOperation=cfg.continuousPaper=true;
        cfg.key=cfg.secret="fixture";cfg.reviewSymbols="005930,000660";
        var transport=org.mockito.Mockito.mock(KisTransport.class);org.mockito.Mockito.when(transport.active()).thenReturn(true);
        var json=JSON.createObjectNode();
        org.mockito.Mockito.when(transport.call(org.mockito.Mockito.eq(KisTransport.Operation.APPROVAL),
            org.mockito.Mockito.anyMap(),org.mockito.Mockito.anyMap(),org.mockito.Mockito.isNull())).thenReturn(
                    json.deepCopy().put("approval_key","fixture-first"),json.deepCopy().put("approval_key","fixture-second"));
        var auth=new com.lee.AllInOneStocks.service.KisAuthService(transport,cfg,clock);
        assertThat(auth.getApprovalKey()).isEqualTo("fixture-first");
        assertThat(auth.getApprovalKey()).isEqualTo("fixture-first");
        auth.invalidateApprovalKey();
        assertThat(auth.getApprovalKey()).isEqualTo("fixture-second");
    }
    @Test void reviewCannotAdmitAnUnconfirmedTradingDayOrOldGrant(){
        var cfg=new KisReadOnlyConfig();cfg.continuousPaper=true;
        assertThatThrownBy(cfg::validate).isInstanceOf(IllegalArgumentException.class);
        cfg.enabled=cfg.dayOperation=cfg.quoteContinuity=cfg.multiExecution=cfg.multiSymbol=cfg.websocket=cfg.plaintext=true;
        cfg.reviewSymbols="005930,000660";cfg.finalProfile=KisReadOnlyConfig.FinalProfile.FINAL_LIVE_A;
        assertThatThrownBy(cfg::validate).isInstanceOf(IllegalArgumentException.class);
    }
}
