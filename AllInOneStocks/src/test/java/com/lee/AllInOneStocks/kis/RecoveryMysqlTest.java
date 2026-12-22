package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lee.AllInOneStocks.global.websocket.KisFrameParser;
import com.lee.AllInOneStocks.paper.PaperMarket;
import com.lee.AllInOneStocks.paper.PaperTrading;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static com.lee.AllInOneStocks.kis.KisPriceContract.Side.*;
import static com.lee.AllInOneStocks.kis.KrxMarketEvidence.*;
import static org.assertj.core.api.Assertions.*;

/** Synthetic login, grants and quotes on an explicitly marked disposable MySQL database. */
abstract class SyntheticPaperMysql {
    static final String SAM="005930", SK="000660";
    static final ObjectMapper JSON=new ObjectMapper().findAndRegisterModules();
    final String user=UUID.randomUUID()+"@example.invalid";
    final DriverManagerDataSource ds=new DriverManagerDataSource(
            "jdbc:mysql://mysql:3306/allinone_demo?allowPublicKeyRetrieval=true&useSSL=false","demo",System.getenv("MYSQL_PASSWORD"));
    final JdbcTemplate db=new JdbcTemplate(ds);
    final TransactionTemplate tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
    @TempDir Path root;
    String account, server, epoch;
    PaperTrading orders;
    PaperGateB gate;
    FinancialFeeds feeds;
    PaperMarket market;
    long volume;
    final Clock liveClock=Clock.systemUTC();
    KrxSessionPolicy.Session phase=KrxSessionPolicy.Session.CONTINUOUS;
    final KrxSessionPolicy calendar=new KrxSessionPolicy() {
        @Override public Session at(long t){return phase;}
        @Override public PaperScheduleChecks.Decision scheduleDecision(String e,long t){return new PaperScheduleChecks.Decision(1,null);}
    };
    KisReadOnlyConfig config;
    KisFeed template;
    Path file;
    void configure(boolean remaining) {}
    Object document(PaperGateB.MultiPermit limits){return limits;}
    void session(boolean remaining) throws Exception {
        config=new KisReadOnlyConfig(); config.enabled=config.multiExecution=config.multiSymbol=config.websocket=config.plaintext=true;
        config.key=config.secret="fixture";config.budget=4;config.reviewSymbols=SAM+","+SK;
        config.gateDate=LocalDate.now(KisBars.SEOUL).toString();config.controlDir=root.toString();
        config.gateSessionId=UUID.randomUUID().toString();
        configure(remaining);
        template=new KisFeed(null,config,calendar,liveClock);
        gate=new PaperGateB(liveClock,root);
        feeds=new FinancialFeeds(config,template,config.reviewSymbols);
        feeds.attachGate(gate);
        market=new PaperMarket(template,gate);
        ReflectionTestUtils.setField(market,"configuredPolicy",PaperMarket.Policy.QUOTE_SIMULATION);
        ReflectionTestUtils.invokeMethod(market,"bindSharedFeeds",feeds,
                new DefaultListableBeanFactory().getBeanProvider(PaperMarket.MultiExecutionGrant.class));
        orders=new PaperTrading(db,market);
        if(account==null)account=tx.execute(s->orders.issue(user));
        Instant now=liveClock.instant();
        var permit=new PaperGateB.Permit(UUID.fromString(config.gateSessionId),LocalDate.parse(config.gateDate),
                now.minusSeconds(1),now.plusSeconds(599),"REAL","KRX","MULTI_KRX","QUOTE_SIMULATION",
                "123456abcdef","sha256:"+"a".repeat(64),"e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                server,UUID.fromString(account),"LOCAL_DERIVED_FILLS","REVIEWED_NO_OUTSTANDING_EXTERNAL_CHECK",2);
        file=Files.createDirectory(root.resolve(config.gateSessionId)).resolve("approval.json");
        JSON.writeValue(file.toFile(),document(new PaperGateB.MultiPermit(permit,
                Map.of(SAM,remaining?Set.of("SELL"):Set.of("BUY","SELL"),SK,Set.of("BUY","SELL")),1,remaining?3:4)));
        arm();
        epoch=UUID.randomUUID().toString();
        feeds.connection(epoch);
        for(String s:List.of(SAM,SK)) for(String tr:List.of(MarketSubscriptions.TRADE,MarketSubscriptions.BOOK))
            feeds.acknowledged(epoch,s,tr);
        tick(SAM,101);tick(SK,201);
    }
    void arm() throws Exception {
        gate.arm(config,template,db,JSON,file,root.resolve("jar"),"123456abcdef","sha256:"+"a".repeat(64));
    }
    void tick(String code,long ask){
        long t=liveClock.millis();
        feeds.event(epoch,MarketSubscriptions.TRADE,new KisFrameParser.Event(code,t,ask-1,0,0,++volume,"OPEN",null,1,
                new KisFrameParser.TradeCodes("","N","","","","")),t);
        feeds.event(epoch,MarketSubscriptions.BOOK,new KisFrameParser.Event(code,t,0,0,0,0,"UNKNOWN",Map.of(
                "askLevels",Collections.nCopies(10,Map.of("price",ask,"quantity",9L)),
                "bidLevels",Collections.nCopies(10,Map.of("price",ask-2,"quantity",9L))),0),t);
    }
    void evidence(String code,String generation,Vi vi,Halt halt,long time) {
        feeds.marketState(new Observation(Origin.MARKET_EVENT,"REAL","KRX",code,generation,time,time,Phase.CONTINUOUS,halt,vi));
    }
    PaperTrading.Fill order(String key,String code,KisPriceContract.Side side,int qty) {
        return tx.execute(s->orders.execute(user,account,key,code,side,qty));
    }
    List<?> ledger() {
        return List.of(db.queryForList("SELECT * FROM paper_accounts WHERE account_id=?",account),
                db.queryForList("SELECT symbol,shares,cost_basis,realized FROM paper_positions WHERE account_id=? ORDER BY symbol",account),
                db.queryForList("SELECT fill_id,HEX(request_key),generation,gross FROM paper_fills WHERE account_id=? ORDER BY fill_id",account));
    }
    void denied(String key,String code,KisPriceContract.Side side,int qty,String why) {
        var before=ledger();
        assertThatThrownBy(()->order(key,code,side,qty)).isInstanceOf(ResponseStatusException.class).hasMessageContaining(why);
        assertThat(ledger()).isEqualTo(before);
    }
    void prepare(String project) throws Exception {
        assertThat(db.queryForList("SELECT id FROM recovery_test_identity",String.class)).containsExactly(project);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM paper_accounts",Integer.class)).isZero();
        for(String s:List.of(SAM,SK))
            db.update("INSERT INTO stock_catalog(code,isin,name,search_name,initials,market,product,raw_group,etp,spac,preferred,active,last_seen_revision) VALUES(?,?,?,?,'A','KOSPI','COMMON','ST','','N','0',1,1)",s,"KRTEST"+s,s,s);
        server=db.queryForObject("SELECT @@server_uuid",String.class);
        Files.writeString(root.resolve("mysql.uuid"),server);Files.createFile(root.resolve("jar"));
        db.update("INSERT INTO users(email,password,nickname) VALUES(?,'fixture','Recovery')",user);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }
}

@EnabledIfEnvironmentVariable(named="RECOVERY_MYSQL_PROJECT", matches="aio-ci-[0-9]+")
class RecoveryMysqlTest extends SyntheticPaperMysql {
    @Test void frozenBuyAndThreeNewFillsAcrossSessions() throws Exception {
        prepare(System.getenv("RECOVERY_MYSQL_PROJECT"));
        try {
            session(false);
            var first=order("old",SAM,BUY,1);
            var saved=ledger();
            String beforeEpoch=epoch;
            Files.createFile(root.resolve("stop-"+config.gateSessionId));
            gate.close();
            gate=new PaperGateB(liveClock,root);
            assertThatThrownBy(this::arm).isInstanceOf(FileAlreadyExistsException.class);
            gate.close();
            session(true);
            assertThat(ledger()).isEqualTo(saved);
            assertThat(order("old",SAM,BUY,1)).isEqualTo(first);
            denied("after-restart",SK,BUY,1,"RESTART_UNVERIFIED");
            // The restart veto requires a later source time than the 2 s clock-skew allowance.
            Thread.sleep(2100);
            tick(SAM,101);tick(SK,201);
            evidence(SK,beforeEpoch,Vi.RELEASED,Halt.CLEAR,liveClock.millis());
            evidence("111111",epoch,Vi.RELEASED,Halt.CLEAR,liveClock.millis());
            evidence(SK,epoch,Vi.UNKNOWN,Halt.CLEAR,liveClock.millis());
            denied("no-current-release",SK,BUY,1,"RESTART_UNVERIFIED");
            evidence(SK,epoch,Vi.RELEASED,Halt.CLEAR,liveClock.millis());
            denied("samsung-still-held",SAM,SELL,1,"RESTART_UNVERIFIED");
            denied("oversize",SK,BUY,2,"MULTI_ORDER_LIMIT");
            var parallel=Executors.newFixedThreadPool(2);
            try {
                var start=new CountDownLatch(1);
                Callable<PaperTrading.Fill> same=()->{start.await();return order("sk-buy",SK,BUY,1);};
                var a=parallel.submit(same);var b=parallel.submit(same);start.countDown();
                assertThat(a.get(10,TimeUnit.SECONDS)).isEqualTo(b.get(10,TimeUnit.SECONDS));
            } finally {parallel.shutdownNow();}
            assertThat(db.queryForObject("SELECT COUNT(*) FROM paper_positions WHERE account_id=? AND shares=1",Integer.class,account)).isEqualTo(2);
            denied("second-buy",SK,BUY,1,"MULTI_ORDER_LIMIT");
            evidence(SAM,epoch,Vi.RELEASED,Halt.CLEAR,liveClock.millis());
            denied("new-samsung-buy",SAM,BUY,1,"MULTI_ORDER_LIMIT");
            evidence(SK,epoch,Vi.ACTIVE,Halt.CLEAR,liveClock.millis());denied("vi",SK,SELL,1,"VI");
            evidence(SK,epoch,Vi.UNKNOWN,Halt.HALTED,liveClock.millis());denied("halt",SK,SELL,1,"HALTED");
            Thread.sleep(5);
            evidence(SK,epoch,Vi.RELEASED,Halt.CLEAR,liveClock.millis());
            assertThat(order("sam-sell",SAM,SELL,1).price()).isEqualTo("99");
            assertThat(order("sk-sell",SK,SELL,1).price()).isEqualTo("199");
            denied("fourth",SK,BUY,1,"MULTI_ORDER_LIMIT");
            assertThat(gate.orderAllowed(UUID.randomUUID().toString(),SAM,"SELL",1,epoch,db)).isFalse();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM paper_fills WHERE account_id=? AND generation=?",Integer.class,account,epoch)).isEqualTo(3);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM paper_fills WHERE account_id=?",Integer.class,account)).isEqualTo(4);
            assertThat(db.queryForObject("SELECT SUM(cost_basis+shares) FROM paper_positions WHERE account_id=?",Long.class,account)).isZero();
            var portfolio=orders.portfolio(user);
            assertThat(portfolio.cash()).isEqualTo("49999996");assertThat(portfolio.totalAssets()).isEqualTo(portfolio.cash());
            assertThat(portfolio.totals().realized()).isEqualTo("-4");
            feeds.connection("");assertThat(gate.active()).isFalse();
            assertThat(market.authority(SK).quote(BUY).available()).isFalse();
            assertThat(order("old",SAM,BUY,1)).isEqualTo(first);
        } finally {if(gate!=null)gate.close();}
    }
}
