package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lee.AllInOneStocks.global.websocket.KisFrameParser;
import com.lee.AllInOneStocks.paper.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.support.ExecutorSubscribableChannel;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import static com.lee.AllInOneStocks.kis.KisPriceContract.Side.*;

/** Runs only in a disposable internal Docker network, with synthetic REAL-shaped events and no wire client. */
public class PaperGateBMysqlProbe {
    static final class Time extends Clock {
        Instant instant=Instant.parse("2026-11-25T01:00:00Z");
        public Instant instant(){return instant;} public ZoneId getZone(){return ZoneOffset.UTC;}
        public Clock withZone(ZoneId zone){return Clock.fixed(instant,zone);}
    }
    private final Time clock=new Time();
    private final DriverManagerDataSource ds=new DriverManagerDataSource("jdbc:mysql://mysql:3306/allinone_demo?allowPublicKeyRetrieval=true&useSSL=false","demo",System.getenv("MYSQL_PASSWORD"));
    private final JdbcTemplate db=new JdbcTemplate(ds);
    private final TransactionTemplate tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
    private final KisReadOnlyConfig c=new KisReadOnlyConfig();
    private final KrxSessionPolicy calendar=new KrxSessionPolicy(Map.of(LocalDate.parse("2026-11-25"),KrxSessionPolicy.Day.regular()),new PaperScheduleChecks(db));
    private final KisFeed feed=new KisFeed(new SimpMessagingTemplate(new ExecutorSubscribableChannel()),c,calendar,clock);
    private final Path dir;
    private final PaperGateB gate;
    private final PaperTrading orders;
    private final String user="probe-"+UUID.randomUUID()+"@demo.invalid";
    private final String id;
    private long volume;
    PaperGateBMysqlProbe() throws Exception {
        dir=Files.createTempDirectory("gate-b-synthetic");gate=new PaperGateB(clock,dir);
        var market=new PaperMarket(feed,gate){
            @Override protected long now(){return clock.millis();}
            @Override protected Policy policy(){return Policy.QUOTE_SIMULATION;}
        };
        orders=new PaperTrading(db,market);tx.setIsolationLevel(java.sql.Connection.TRANSACTION_READ_COMMITTED);
        db.update("INSERT INTO users(email,nickname,password) VALUES(?,'Gate B fixture','disabled')",user);
        id=tx.execute(s->orders.issue(user));
        c.enabled=c.gateA=c.gateB=c.websocket=c.plaintext=true;c.key=c.secret="synthetic";c.budget=2;
        c.controlDir=dir.toString();c.gateDate="2026-11-25";c.gateSessionId=UUID.randomUUID().toString();
    }
    private void arm() throws Exception {
        var json=new ObjectMapper().findAndRegisterModules();
        var jar=Path.of("/app/app.jar");String digest;
        try(var in=Files.newInputStream(jar)){var hash=MessageDigest.getInstance("SHA-256");try(var stream=new java.security.DigestInputStream(in,hash)){stream.transferTo(java.io.OutputStream.nullOutputStream());}digest=HexFormat.of().formatHex(hash.digest());}
        String uuid=db.queryForObject("SELECT @@server_uuid",String.class);Files.writeString(dir.resolve("mysql.uuid"),uuid);
        String container=System.getenv("HOSTNAME"),image=System.getenv("PROBE_IMAGE");
        var p=new PaperGateB.Permit(UUID.fromString(c.gateSessionId),LocalDate.parse(c.gateDate),clock.instant(),clock.instant().plusSeconds(400),
            "REAL","KRX","005930","QUOTE_SIMULATION",container,image,digest,uuid,UUID.fromString(id),"LOCAL_DERIVED_FILLS","REVIEWED_NO_OUTSTANDING_EXTERNAL_CHECK",1);
        Path file=dir.resolve("approval.json");json.writeValue(file.toFile(),p);
        gate.arm(c,feed,db,json,file,jar,container,image);
    }
    private void tick(String halt,long size){
        long now=clock.millis();
        feed.accept(new KisFrameParser.Event("005930",now,100,0,0,++volume,halt.equals("N")?"OPEN":"UNKNOWN",null,1,new KisFrameParser.TradeCodes("",halt,"","","","")),now);
        feed.accept(new KisFrameParser.Event("005930",now,0,0,0,0,"UNKNOWN",Map.of(
            "askLevels",Collections.nCopies(10,Map.of("price",101L,"quantity",size)),
            "bidLevels",Collections.nCopies(10,Map.of("price",99L,"quantity",size))),0),now);
    }
    private void connect(){feed.connection("CONNECTED");for(String tr:List.of("H0STCNT0","H0STASP0","H0STMKO0"))feed.acknowledged(tr,feed.generation());}
    private PaperTrading.Fill order(String key,KisPriceContract.Side side,int qty){return tx.execute(s->orders.execute(user,id,key,"005930",side,qty));}
    private String ledger(){return db.queryForList("SELECT * FROM paper_accounts WHERE account_id=?",id).toString()
            +db.queryForList("SELECT fill_id,HEX(request_key),price,gross,side,quantity,decided_at,realized_delta FROM paper_fills WHERE account_id=? ORDER BY fill_id",id);}
    private void check(String name,boolean result){if(!result)throw new AssertionError(name);System.out.println("GATE_B_PASS "+name);}
    private void denied(String name,String expected,int qty){String before=ledger();
        try{order(UUID.randomUUID().toString(),BUY,qty);throw new AssertionError(name);}
        catch(ResponseStatusException e){check(name,e.getStatusCode().value()==422 && expected.equals(e.getReason()) && before.equals(ledger()));}}
    void run() throws Exception {
        connect();tick("N",1);denied("no-grant","PAPER_NOT_AUTHORIZED",1);
        arm();check("one-use-grant",gate.active());tick("?",1);denied("unknown-halt","UNKNOWN_HALT",1);
        tick("N",0);denied("no-quantity","MISSING_SIDE",1);
        tick("N",1);clock.instant=clock.instant.plusSeconds(21);denied("expired-price","STALE",1);tick("N",1);
        var ticket=calendar.beginCheck("REAL",clock.millis());denied("pending-calendar","CHECK_PENDING",1);
        calendar.completeCheck(ticket,clock.millis(),false);denied("calendar-conflict","SCHEDULE_CONFLICT",1);
        var newer=calendar.beginCheck("REAL",clock.millis());calendar.completeCheck(newer,clock.millis(),true);
        denied("session-size-budget","GATE_B_ORDER_LIMIT",2);
        var buy=order("gate-b-buy",BUY,1);
        check("approved-buy-at-ask",buy.price().equals("101")&&buy.quantity()==1&&buy.viState().equals("UNKNOWN"));
        denied("repeat-direction","GATE_B_ORDER_LIMIT",1);
        var sell=order("gate-b-sell",SELL,1);
        var portfolio=orders.portfolio(user);
        check("approved-sell-at-bid",sell.price().equals("99") && portfolio.shares()==0 && portfolio.cost().equals("0")
                && portfolio.realized().equals("-2") && portfolio.cash().equals("49999998"));
        // Observe the production quote decision separately from the spent per-side budget.
        var market=new PaperMarket(feed,gate){protected long now(){return clock.millis();}protected Policy policy(){return Policy.QUOTE_SIMULATION;}};
        var vi=new KrxMarketEvidence.Observation(KrxMarketEvidence.Origin.TRADE,"REAL","KRX","005930",feed.generation(),clock.millis(),
            clock.millis(),KrxMarketEvidence.Phase.UNKNOWN,KrxMarketEvidence.Halt.CLEAR,KrxMarketEvidence.Vi.ACTIVE);
        String before=ledger();feed.observeSimulation(vi);tick("N",1);
        check("unreleased-vi",market.quote(BUY).decision().equals("VI") && before.equals(ledger()));
        feed.connection("DISCONNECTED");check("disconnected",!market.quote(BUY).available());
        connect();tick("N",1);check("replacement-generation",!market.quote(BUY).available());
        Files.createFile(dir.resolve("stop-"+c.gateSessionId));denied("ended-grant","PAPER_NOT_AUTHORIZED",1);
        check("confirmed-replay",buy.equals(order("gate-b-buy",BUY,1)) && before.equals(ledger()));gate.close();
    }
    public static void main(String[] args) throws Exception {new PaperGateBMysqlProbe().run();}
}
