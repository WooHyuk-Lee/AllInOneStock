package com.lee.AllInOneStocks.kis;

import com.lee.AllInOneStocks.paper.PaperController;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static com.lee.AllInOneStocks.kis.KisPriceContract.Side.*;
import static com.lee.AllInOneStocks.kis.KisReadOnlyConfig.FinalProfile.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@EnabledIfEnvironmentVariable(named="FINAL_MYSQL_PROJECT",matches="aio-ci-[0-9]+")
class FinalProfileMysqlTest extends SyntheticPaperMysql {
    private final Map<String,Integer> caps=Map.of("REST",12,"CONNECT",4,"REGISTER",24,"TOKEN",3,"APPROVAL",3);
    private KisReadOnlyConfig.FinalProfile profile=FINAL_LIVE_A;

    @Override void configure(boolean remaining){
        config.finalProfile=profile;
        config.quoteContinuity=config.dayOperation=true;
        config.multiMaxConnections=profile==FINAL_LIVE_A?2:1;
    }
    @Override Object document(PaperGateB.MultiPermit limits){
        var grant=new PaperGateB.MultiPermit(limits.session(),limits.directions(),1,profile==FINAL_LIVE_A?0:4);
        return new PaperGateB.ContinuityPermit(grant,profile.name(),caps,1000,60000);
    }
    private void acknowledge(){
        for(String s:List.of(SAM,SK)) {
            for(String channel:List.of(MarketSubscriptions.TRADE,MarketSubscriptions.BOOK,MarketSubscriptions.STATUS))
                feeds.acknowledged(epoch,s,channel);
            tick(s,s.equals(SAM)?101:201);
        }
    }
    private int httpBuy(String key){
        var mvc=MockMvcBuilders.standaloneSetup(new PaperController(orders,market)).build();
        return tx.execute(status->{
            try{return mvc.perform(post("/api/paper/accounts/{id}/orders",account)
                    .principal(new UsernamePasswordAuthenticationToken(user,null,List.of()))
                    .header("Idempotency-Key",key).contentType("application/json")
                    .content("{\"symbol\":\"005930\",\"side\":\"BUY\",\"quantity\":1}"))
                    .andReturn().getResponse().getStatus();}
            catch(Exception e){throw new IllegalStateException(e);}
        });
    }
    @Test void separateProfilesShareRestrictionsAndBudgetButNeverShareTradingPermission() throws Exception {
        prepare(System.getenv("FINAL_MYSQL_PROJECT"));
        var day=LocalDate.now(KisBars.SEOUL);
        var rows=new StringBuilder();
        for(String kind:new TreeSet<>(caps.keySet())){
            int used=kind.equals("REST")?2:0;
            db.update("INSERT INTO paper_provider_budget VALUES(?,?,?,?,?)",day,kind,caps.get(kind),used,used);
            rows.append(day+"|"+kind+"|"+caps.get(kind)+"|"+used+"|"+used+"\n");
        }
        Files.writeString(root.resolve("final-budget.sha256"),HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(rows.toString().getBytes(StandardCharsets.US_ASCII))));
        for(String code:List.of(SAM,SK)){
            var journal=new RestrictionJournal(db,root,"REAL",code,true,1);
            if(code.equals(SK))journal.veto(RestrictionJournal.HALT,"previous",2,2);
            journal.close();
        }
        account=tx.execute(s->new com.lee.AllInOneStocks.paper.PaperTrading(db,null).issue(user));
        JSON.writeValue(root.resolve("final-binding.json").toFile(),new PaperGateB.FinalBinding("aio-paper-final-06c",
                server,UUID.fromString(account),"sha256:"+"a".repeat(64),"e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"));
        try{
            session(false);acknowledge();
            assertThat(market.authority(SAM).quote(BUY).available()).isTrue();
            assertThat(market.authority(SK).quote(BUY).decision()).isEqualTo("HALTED");
            var before=ledger();
            var pool=Executors.newFixedThreadPool(2);
            try{
                var jobs=pool.invokeAll(List.<Callable<Integer>>of(()->httpBuy("observe-1"),()->httpBuy("observe-2")));
                for(var job:jobs)assertThat(job.get()).isEqualTo(422);
            }finally{pool.shutdownNow();}
            feeds.connection("");assertThat(market.authority(SAM).quote(BUY).available()).isFalse();
            epoch=UUID.randomUUID().toString();feeds.connection(epoch);acknowledge();
            assertThat(market.authority(SAM).quote(BUY).available()).isTrue();
            assertThat(httpBuy("observe-reconnected")).isEqualTo(422);
            assertThat(ledger()).isEqualTo(before);
            gate.reserve("REST");
            for(int i=0;i<12;i++)gate.reserve("REGISTER");
            assertThatThrownBy(()->gate.reserve("REGISTER")).hasMessageContaining("PROVIDER_BUDGET_BLOCKED");
            assertThat(gate.active()).isFalse();gate.close();
            profile=FINAL_LIVE_B;session(false);acknowledge();
            assertThat(db.queryForObject("SELECT used_count FROM paper_provider_budget WHERE operation='REST'",Integer.class)).isEqualTo(3);
            assertThat(db.queryForObject("SELECT used_count FROM paper_provider_budget WHERE operation='REGISTER'",Integer.class)).isEqualTo(12);
            assertThat(gate.orderAllowed(UUID.randomUUID().toString(),SAM,"BUY",1,epoch,db)).isFalse();
            denied("inherited-halt",SK,BUY,1,"HALTED");
            Thread.sleep(10);
            evidence(SK,epoch,KrxMarketEvidence.Vi.RELEASED,KrxMarketEvidence.Halt.CLEAR,liveClock.millis());
            var buyers=Executors.newFixedThreadPool(2);
            String firstKey;
            try{
                var jobs=buyers.invokeAll(List.<Callable<Integer>>of(()->httpBuy("race-1"),()->httpBuy("race-2")));
                var statuses=List.of(jobs.get(0).get(),jobs.get(1).get());
                assertThat(statuses).containsExactlyInAnyOrder(200,422);
                firstKey=statuses.get(0)==200?"race-1":"race-2";
            }finally{buyers.shutdownNow();}
            var first=order(firstKey,SAM,BUY,1);
            assertThat(order(firstKey,SAM,BUY,1)).isEqualTo(first);
            denied("repeat",SAM,BUY,1,"MULTI_ORDER_LIMIT");
            denied("size",SK,BUY,2,"MULTI_ORDER_LIMIT");
            order("second",SK,BUY,1);
            assertThat(orders.portfolio(user).positions()).hasSize(2).allMatch(p->p.shares()==1);
            order("third",SAM,SELL,1);order("fourth",SK,SELL,1);
            denied("fifth",SK,BUY,1,"MULTI_ORDER_LIMIT");
            assertThat(orders.portfolio(user).cash()).isEqualTo("49999996");
            feeds.connection("");assertThat(gate.active()).isFalse();gate.close();
            profile=FINAL_LIVE_A;session(false);acknowledge();
            assertThat(order(firstKey,SAM,BUY,1)).isEqualTo(first);
            assertThat(httpBuy("observe-again")).isEqualTo(422);
            Files.createFile(root.resolve("stop-"+config.gateSessionId));
            assertThat(gate.active()).isFalse();
            assertThat(order(firstKey,SAM,BUY,1)).isEqualTo(first);
            gate.close();
            db.update("UPDATE paper_provider_budget SET used_count=0 WHERE operation='REST'");
            assertThatThrownBy(()->session(false)).hasMessageContaining("DAY_BUDGET_UNVERIFIED");
        }finally{if(gate!=null)gate.close();}
    }
}
