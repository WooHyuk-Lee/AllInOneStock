package com.lee.AllInOneStocks.kis;

import com.lee.AllInOneStocks.global.websocket.KisFrameParser;
import com.lee.AllInOneStocks.paper.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;
import static com.lee.AllInOneStocks.kis.ContinuousPaperTest.*;
import static com.lee.AllInOneStocks.kis.KisPriceContract.Side.*;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="CONTINUOUS_MYSQL_PROJECT",matches="aio-ci-[0-9]+")
class ContinuousPaperMysqlTest extends SyntheticPaperMysql {
    private final Time clock=new Time();
    private Path origin,reviews;
    private String seal,anchor,image="sha256:"+"b".repeat(64);
    private KrxSessionPolicy schedule;
    private void start() throws Exception {
        template=new KisFeed(null,config,schedule,clock);
        gate=new PaperGateB(clock,root);
        gate.armService(config,template,db,JSON,origin,reviews,root.resolve("jar"),image,"abcdefabcdef");
        feeds=new FinancialFeeds(config,template,config.reviewSymbols);feeds.attachGate(gate);
        market=new PaperMarket(template,gate){@Override protected long now(){return clock.millis();}};
        ReflectionTestUtils.setField(market,"configuredPolicy",PaperMarket.Policy.QUOTE_SIMULATION);
        ReflectionTestUtils.invokeMethod(market,"bindSharedFeeds",feeds,new DefaultListableBeanFactory().getBeanProvider(PaperMarket.MultiExecutionGrant.class));
        orders=new PaperTrading(db,market);
    }
    private void connect() {
        epoch=UUID.randomUUID().toString();feeds.connection(epoch);
        for(String code:List.of(SAM,SK)){
            for(String channel:List.of(MarketSubscriptions.TRADE,MarketSubscriptions.BOOK,MarketSubscriptions.STATUS))
                feeds.acknowledged(epoch,code,channel);
            long t=clock.millis();long ask=code.equals(SAM)?101:201;
            feeds.event(epoch,MarketSubscriptions.TRADE,new KisFrameParser.Event(code,t,ask-1,0,0,++volume,"OPEN",null,1,
                new KisFrameParser.TradeCodes("","N","","","","")),t);
            feeds.event(epoch,MarketSubscriptions.BOOK,new KisFrameParser.Event(code,t,0,0,0,0,"UNKNOWN",Map.of(
                    "askLevels",Collections.nCopies(10,Map.of("price",ask,"quantity",9L)),
                    "bidLevels",Collections.nCopies(10,Map.of("price",ask-2,"quantity",9L))),0),t);
        }
    }
    @Test void enrolledFridayToMondayTradingAndRestartOnActualMysql() throws Exception {
        String port=System.getenv("CONTINUOUS_TEST_LOOPBACK_PORT");
        if(port!=null){int p=Integer.parseInt(port);assertThat(p).isBetween(1024,65535);
            ds.setUrl("jdbc:mysql://127.0.0.1:"+p+"/allinone_demo?allowPublicKeyRetrieval=true&useSSL=false");}
        prepare(System.getenv("CONTINUOUS_MYSQL_PROJECT"));
        schedule=new KrxSessionPolicy(Map.of(MON,KrxSessionPolicy.Day.regular()),new PaperScheduleChecks(db));
        origin=Files.createDirectory(root.resolve("prior"));reviews=Files.createDirectory(root.resolve("reviews"));
        String protectedEmail=UUID.randomUUID()+"@example.invalid";
        db.update("INSERT INTO users(email,password,nickname) VALUES(?,'fixture','Anchor')",protectedEmail);
        orders=new PaperTrading(db,null);
        anchor=tx.execute(s->orders.issue(protectedEmail));account=tx.execute(s->orders.issue(user));
        String jarHash=ContinuousPaper.hash(new byte[0]);
        var old=new PaperGateB.FinalBinding("aio-paper-final-06c",server,UUID.fromString(anchor),"sha256:"+"a".repeat(64),jarHash);
        JSON.writeValue(root.resolve("final-binding.json").toFile(),old);
        var target=JSON.valueToTree(old);
        ((com.fasterxml.jackson.databind.node.ObjectNode)target).put("providerKeyHash",ContinuousPaper.hash("fixture".getBytes()));
        String sourceDb=UUID.randomUUID().toString();
        var history=JSON.writeValueAsBytes(Map.of("sourceDb",sourceDb,"observationGaps","UNKNOWN","externalUsageReconciled",true,
                "providerKeyHash",ContinuousPaper.hash("fixture".getBytes())));
        Files.write(origin.resolve("final-control-export.json"),history);Files.writeString(origin.resolve("mysql.uuid"),sourceDb);
        String export=ContinuousPaper.hash(history);
        Files.writeString(root.resolve("final-origin.sha256"),export);
        byte[] raw=JSON.writeValueAsBytes(Map.of("target",target,"exportSha256",export,"sourceDb",sourceDb));
        Files.write(origin.resolve("final-transfer.sealed"),raw);seal=ContinuousPaper.hash(raw);
        Files.writeString(origin.resolve("final-transfer.used"),seal);
        JSON.writeValue(reviews.resolve("service-binding.json").toFile(),new ContinuousPaper.Binding(seal,"abcdefabcdef",image,jarHash,"PERSONAL_LOCAL_DERIVED_FILLS"));
        var previous=seed(db,root);
        var day=JSON.valueToTree(plan(MON,previous));
        ((com.fasterxml.jackson.databind.node.ObjectNode)day).put("registrationSeal",seal);
        JSON.writeValue(reviews.resolve("usage-"+MON+".json").toFile(),day);
        for(String code:List.of(SAM,SK)){
            db.update("INSERT INTO paper_quote_sessions(environment,symbol,claimed) VALUES('REAL',?,TRUE) ON DUPLICATE KEY UPDATE claimed=TRUE",code);
            var journal=new RestrictionJournal(db,root,"REAL",code,true,1);
            if(code.equals(SK))journal.veto(RestrictionJournal.HALT,"Friday",2,2);
            journal.close();
        }
        config=new KisReadOnlyConfig();config.enabled=config.dayOperation=config.multiSymbol=config.multiExecution=true;
        config.quoteContinuity=config.websocket=config.plaintext=config.continuousPaper=true;
        config.reviewSymbols=SAM+","+SK;config.key=config.secret="fixture";
        try {
            start();
            db.execute("ALTER TABLE paper_provider_budget ADD CONSTRAINT simulated_insert_failure CHECK(trade_day<'2026-12-14' OR operation<>'REGISTER')");
            assertThat(gate.active()).isFalse();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM paper_provider_budget",Integer.class)).isEqualTo(5);
            assertThat(Files.readString(root.resolve("final-budget.sha256"))).isEqualTo(previous);
            db.execute("ALTER TABLE paper_provider_budget DROP CHECK simulated_insert_failure");
            clock.instant=clock.instant.plusSeconds(6);
            assertThat(gate.active()).isTrue();
            var rival=new PaperGateB(clock,root);
            try {assertThatThrownBy(()->rival.armService(config,template,db,JSON,origin,reviews,root.resolve("jar"),image,"abcdefabcdef"))
                      .isInstanceOf(java.nio.channels.OverlappingFileLockException.class);}
            finally{rival.close();}
            connect();
            assertThat(gate.orderAllowed(anchor,SAM,"BUY",2,epoch,db)).isFalse();
            denied("halted",SK,BUY,1,"HALTED");
            var fill=order("two-shares",SAM,BUY,2);
            assertThat(order("repeated-side",SAM,BUY,2).id()).isNotEqualTo(fill.id());
            var before=ledger();
            assertThatThrownBy(()->tx.execute(s->orders.execute(protectedEmail,account,"foreign",SAM,SELL,1)))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
            String first=epoch;feeds.connection("");
            assertThat(gate.permits(SAM,first)).isFalse();assertThat(order("two-shares",SAM,BUY,2)).isEqualTo(fill);
            assertThat(ledger()).isEqualTo(before);gate.close();
            start();assertThat(gate.permits(SAM,first)).isFalse();connect();
            assertThat(market.authority(SK).quote(BUY).decision()).isEqualTo("HALTED");
            assertThat(order("four-shares",SAM,SELL,4).quantity()).isEqualTo(4);
            var finalLedger=ledger();
            clock.instant=MON.atTime(15,35).atZone(KisBars.SEOUL).toInstant();
            assertThat(gate.permits(SAM,epoch)).isFalse();
            assertThat(order("two-shares",SAM,BUY,2)).isEqualTo(fill);assertThat(ledger()).isEqualTo(finalLedger);
            assertThat(db.queryForObject("SELECT SUM(used_count) FROM paper_provider_budget WHERE trade_day=?",Integer.class,FRI)).isEqualTo(5);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM paper_provider_budget WHERE trade_day=?",Integer.class,MON)).isEqualTo(5);
            assertThat(db.queryForObject("SELECT cash FROM paper_accounts WHERE account_id=?",Long.class,anchor)).isEqualTo(50000000);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM paper_fills WHERE account_id=?",Integer.class,anchor)).isZero();
        } finally {if(gate!=null)gate.close();}
    }
}
