package com.lee.AllInOneStocks.kis;

import java.nio.file.Files;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.web.server.ResponseStatusException;
import static com.lee.AllInOneStocks.kis.KisPriceContract.Side.*;
import static com.lee.AllInOneStocks.kis.KrxMarketEvidence.*;
import static org.assertj.core.api.Assertions.*;

/** Synthetic transport and operator inputs, real InnoDB and production financial services. */
@EnabledIfEnvironmentVariable(named="CONTINUITY_MYSQL_PROJECT",matches="aio-ci-[0-9]+")
class ContinuityMysqlTest extends SyntheticPaperMysql {
    final Map<String,Integer> caps=Map.of("TOKEN",2,"APPROVAL",2,"REST",4,"CONNECT",4,"REGISTER",24);
    @Override void configure(boolean remaining){
        config.quoteContinuity=true;config.dayOperation=!remaining;
        config.multiMaxConnections=remaining?1:2;
    }
    @Override Object document(PaperGateB.MultiPermit limits){
        return new PaperGateB.ContinuityPermit(limits,config.dayOperation?"REVIEWED_TRADING_DAY":"REMAINDER_600",
                config.dayOperation?caps:Map.of(),1000,config.dayOperation?60000:0);
    }
    MarketSubscriptions channels;
    void connectChannels(){
        channels=new MarketSubscriptions();channels.attachFinancialFeeds(feeds);
        epoch=UUID.randomUUID().toString();channels.reset(epoch);
        var commands=channels.commands(liveClock.millis());
        assertThat(commands).hasSize(6).doesNotHaveDuplicates();
        assertThat(market.authority(SK).quote(BUY).available()).isFalse();
        for(var command:commands)channels.ack(epoch,command.code(),command.channel(),true,"OPSP0000");
        tick(SAM,101);tick(SK,201);
    }
    void release(String code) throws Exception {
        long before=liveClock.millis();
        while(liveClock.millis()==before)Thread.sleep(1);
        evidence(code,epoch,Vi.RELEASED,Halt.CLEAR,liveClock.millis());
    }
    void testAccountLock(Runnable change,String why) throws Exception {
        var worker=Executors.newSingleThreadExecutor();
        var started=new CountDownLatch(1);
        var before=ledger();
        try(var conn=ds.getConnection()){
            conn.setAutoCommit(false);
            try(var lock=conn.prepareStatement("SELECT cash FROM paper_accounts WHERE account_id=? FOR UPDATE")){
                lock.setString(1,account);try(var rows=lock.executeQuery()){assertThat(rows.next()).isTrue();}
            }
            var result=worker.submit(()->{started.countDown();return order("waiting-"+why,SK,SELL,1);});
            assertThat(started.await(5,TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(()->result.get(150,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            change.run();conn.commit();
            assertThatThrownBy(()->result.get(10,TimeUnit.SECONDS)).hasRootCauseInstanceOf(ResponseStatusException.class)
                    .hasStackTraceContaining(why);
        } finally {worker.shutdownNow();}
        assertThat(ledger()).isEqualTo(before);
    }
    @Test void recoverKnownHistoryAndRemainderWithoutInventingAnExchangeClear() throws Exception {
        prepare(System.getenv("CONTINUITY_MYSQL_PROJECT"));
        var day=LocalDate.now(KisBars.SEOUL);
        caps.forEach((kind,cap)->db.update("INSERT INTO paper_provider_budget VALUES(?,?,?,0,0)",day,kind,cap));
        try {
            session(false);connectChannels();gate.reserve("TOKEN");gate.reserve("CONNECT");
            var original=order("old",SAM,BUY,1);
            assertThat(original.viState()).isEqualTo("UNKNOWN");
            assertThat(orders.portfolio(user).totals().valuationStatus()).isEqualTo("COMPLETE");
            phase=KrxSessionPolicy.Session.CLOSED;
            var afterClose=orders.portfolio(user);
            assertThat(afterClose.positions().get(0).markStatus()).isEqualTo("REFERENCE_AFTER_CLOSE");
            assertThat(afterClose.totals().unrealized()).isEqualTo("-1");
            assertThat(market.authority(SAM).quote(SELL).available()).isFalse();
            phase=KrxSessionPolicy.Session.CONTINUOUS;
            for(int i=0;i<1000;i++){
                channels.join("viewer",SK);channels.leave("viewer",liveClock.millis());
                assertThat(channels.commands(liveClock.millis())).isEmpty();
            }
            assertThat(channels.closeCommands()).hasSize(6);
            var oldEpoch=epoch;
            channels.reset("");
            assertThat(gate.active()).isTrue();
            assertThat(orders.portfolio(user).totals().valuationStatus()).isEqualTo("REFERENCE");
            assertThat(market.authority(SAM).quote(SELL).available()).isFalse();
            gate.reserve("CONNECT");connectChannels();
            channels.status(oldEpoch,new MarketEvent(SK,"Y","","","","","","","K"),liveClock.millis());
            testAccountLock(()->channels.status(epoch,new MarketEvent(SK,"Y","","","","","","","K"),liveClock.millis()),"HALTED");
            assertThat(market.authority(SAM).quote(SELL).available()).isTrue();
            gate.close();
            session(false);connectChannels();
            denied("sticky",SK,BUY,1,"HALTED");
            evidence(SK,oldEpoch,Vi.RELEASED,Halt.CLEAR,liveClock.millis());
            denied("old-generation",SK,BUY,1,"HALTED");
            release(SK);
            assertThat(market.authority(SK).quote(BUY).available()).isTrue();
            gate.reserve("CONNECT");
            testAccountLock(()->{try{Files.createFile(root.resolve("stop-"+config.gateSessionId));}
                catch(java.io.IOException e){throw new AssertionError(e);}},"PAPER_NOT_AUTHORIZED");
            assertThat(db.queryForObject("SELECT used_count FROM paper_provider_budget WHERE operation='CONNECT'",Integer.class)).isEqualTo(3);
            gate.close();

            session(true);
            gate.reserve("CONNECT");
            denied("not-ready",SK,BUY,1,"STATUS_UNACKNOWLEDGED");
            // This profile has no reconnect allowance. Complete the initial six registrations on the same epoch.
            for(String s:List.of(SK,SAM))feeds.acknowledged(epoch,s,MarketSubscriptions.STATUS);
            assertThat(order("old",SAM,BUY,1)).isEqualTo(original);
            assertThat(market.authority(SK).quote(BUY).facts().vi()).isEqualTo("UNKNOWN");
            var buy=order("sk-buy",SK,BUY,1);
            assertThat(order("sk-buy",SK,BUY,1)).isEqualTo(buy);
            assertThat(orders.portfolio(user).positions()).allMatch(p->p.shares()==1);
            denied("repeat-sam-buy",SAM,BUY,1,"MULTI_ORDER_LIMIT");
            evidence(SK,epoch,Vi.ACTIVE,Halt.UNKNOWN,liveClock.millis());
            denied("vi",SK,SELL,1,"VI");
            release(SK);
            assertThat(order("sell-sam",SAM,SELL,1).price()).isEqualTo("99");
            assertThat(order("sell-sk",SK,SELL,1).price()).isEqualTo("199");
            denied("fourth",SK,BUY,1,"MULTI_ORDER_LIMIT");
            var portfolio=orders.portfolio(user);
            assertThat(portfolio.cash()).isEqualTo("49999996");
            assertThat(portfolio.totalAssets()).isEqualTo(portfolio.cash());
            assertThat(portfolio.totals().realized()).isEqualTo("-4");
            assertThat(portfolio.positions()).allMatch(p->p.shares()==0 && p.cost().equals("0"));
            assertThat(db.queryForObject("SELECT COUNT(*) FROM paper_fills",Integer.class)).isEqualTo(4);
            Files.writeString(root.resolve("restrictions-REAL-"+SAM+".sha256"),"0".repeat(64));
            denied("corrupt",SAM,SELL,1,"RESTRICTION_UNVERIFIED");
            assertThat(market.authority(SK).quote(SELL).available()).isTrue();
            assertThatThrownBy(()->gate.reserve("CONNECT")).hasMessageContaining("PROVIDER_BUDGET_BLOCKED");
            assertThat(gate.active()).isFalse();
            gate.close();assertThat(order("old",SAM,BUY,1)).isEqualTo(original);
            assertThatThrownBy(()->session(false)).hasMessageContaining("GATE_B_DENIED");
        } finally {if(gate!=null)gate.close();}
    }
}
