package com.lee.AllInOneStocks.paper;

import com.lee.AllInOneStocks.kis.*;
import com.lee.AllInOneStocks.global.websocket.KisFrameParser;
import org.springframework.context.annotation.*;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.support.ExecutorSubscribableChannel;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Test classpath only. No credential, external transport, production subscription or writable HTTP control. */
@Configuration
@org.springframework.scheduling.annotation.EnableScheduling
@Profile("paper-b-fixture")
public class PaperFixtureConfiguration {
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    static final LocalDate DAY = LocalDate.of(2026,11,25);
    static final class FixtureDay extends KrxSessionPolicy {
        private boolean expired;
        FixtureDay(PaperScheduleChecks checks){ super(Map.of(DAY,Day.regular()),checks); }
        @Override public Session at(long now){ return expired ? Session.UNKNOWN_DAY : super.at(now); }
    }
    @Bean @Primary FixtureMarket fixtureMarket(org.springframework.jdbc.core.JdbcTemplate db,
            @org.springframework.beans.factory.annotation.Value("${paper.fixture-multi:false}") boolean multi) {
        Clock clock = Clock.offset(Clock.systemUTC(),Duration.between(Instant.now(),DAY.atTime(10,0).atZone(SEOUL).toInstant()));
        var config = new KisReadOnlyConfig();
        config.enabled = true;
        config.environment = "SYNTHETIC";
        var calendar = new FixtureDay(new PaperScheduleChecks(db));
        var feed = new KisFeed(new SimpMessagingTemplate(new ExecutorSubscribableChannel()),config,calendar,clock);
        feed.beginSimulation(db.update("UPDATE paper_quote_sessions SET claimed=TRUE WHERE environment=? AND symbol=? AND claimed=FALSE",
                "SYNTHETIC",PaperMarket.SYMBOL)==1);
        if (multi) {
            var secondConfig=new KisReadOnlyConfig();
            secondConfig.enabled=true;
            secondConfig.environment="SYNTHETIC";
            secondConfig.symbol="000660";
            var second=new KisFeed(new SimpMessagingTemplate(new ExecutorSubscribableChannel()),secondConfig,
                    new FixtureDay(new PaperScheduleChecks(db)),clock);
            // No persisted approval for a second synthetic lane. Require a fresh explicit release.
            second.beginSimulation(false);
            return new FixtureMarket(feed,clock,PaperMarket.SYMBOL,new FixtureMarket(second,clock,secondConfig.symbol));
        }
        return new FixtureMarket(feed,clock,PaperMarket.SYMBOL);
    }

    public static class FixtureMarket extends PaperMarket {
        private final Clock clock;
        private final KisFeed feed;
        private SessionEvidence session;
        private KrxMarketEvidence.Observation observation;
        private String appliedControl = "";
        private String lastScheduleControl = "";
        private Policy selected = Policy.STRICT_MARKET;
        @Override protected Policy policy() { return selected; }
        @Override protected KrxMarketEvidence.Observation observation() { return observation; }
        private String epoch = "";
        private long volume;
        private final String symbol;
        private final FixtureMarket secondary;
        FixtureMarket(KisFeed feed,Clock clock,String symbol,FixtureMarket... otherLanes) {
            super(feed,symbol,otherLanes);
            secondary=otherLanes.length == 0 ? null : otherLanes[0];
            this.symbol=symbol; this.feed=feed; this.clock=clock;
            session=new SessionEvidence("UNKNOWN","FIXTURE",DAY,0,null);
        }
        @Override protected String source() { return "SYNTHETIC"; }
        @Override protected long now() { return clock.millis(); }
        @Override protected boolean executionApproved() { return true; }
        @Override protected SessionEvidence evidence() { return observation == null ? session : evidenceFrom(observation); }

        @Scheduled(fixedDelay=150)
        public void refresh() throws Exception {
            // File I/O is outside both the feed monitor and the order transaction.
            Properties p=new Properties();
            try(var in=Files.newBufferedReader(Path.of("/fixture-controls/market.properties"))) { p.load(in); }
            if (secondary!=null) {
                Properties next=new Properties();
                next.putAll(p);
                next.setProperty("ask","120000");
                next.setProperty("bid","119800");
                next.setProperty("mark","119900");
                for (var key:p.stringPropertyNames()) if (key.startsWith(secondary.symbol+"."))
                    next.setProperty(key.substring(secondary.symbol.length()+1),p.getProperty(key));
                next.remove("opening");
                secondary.apply(next);
            }
            apply(p);
        }
        private void apply(Properties p) {
            String revision=p.getProperty("epoch","initial");
            String state=p.getProperty("state","NORMAL");
            long ask=Long.parseLong(p.getProperty("ask","70000")), bid=Long.parseLong(p.getProperty("bid","69900"));
            long mark=Long.parseLong(p.getProperty("mark","70000")), size=Long.parseLong(p.getProperty("size","100000"));
            String control=p.getProperty("control","");
            String opening=p.getProperty("opening","");
            if(!opening.isEmpty() && !control.equals(lastScheduleControl)) {
                var ticket=feed.calendar().beginCheck("SYNTHETIC",now());
                if(!opening.equals("INCOMPLETE"))feed.calendar().completeCheck(ticket,now(),switch(opening){
                    case "OPEN" -> true;
                    case "CLOSED" -> false;
                    default -> throw new IllegalArgumentException("Unknown synthetic opening evidence");
                });
                feed.calendar().endCheck(ticket);
                lastScheduleControl=control;
            }
            synchronized(feed) {
                selected=Policy.valueOf(p.getProperty("policy","STRICT_MARKET"));
                appliedControl=p.getProperty("control","");
                ((FixtureDay)feed.calendar()).expired=selected==Policy.QUOTE_SIMULATION && state.equals("UNKNOWN_DAY");
                if(!revision.equals(epoch)) {feed.connection("CONNECTING");feed.connection("CONNECTED");epoch=revision;}
                long now=now();
                if(state.equals("DISCONNECTED")) {feed.connection("DISCONNECTED");return;}
                if(!feed.snapshot().connection().equals("CONNECTED")) feed.connection("CONNECTED");
                feed.acknowledged("H0STCNT0",feed.generation());
                if(state.equals("UNACKNOWLEDGED")) feed.unacknowledged("H0STASP0");
                else feed.acknowledged("H0STASP0",feed.generation());
                session=new SessionEvidence(state.equals("NORMAL")?"CONTINUOUS_NO_VI":state,"SYNTHETIC_SCHEDULE",
                        DAY,now,state.equals("GENERATION")?"retired":feed.generation());
                observation=null;
                if (Set.of("NORMAL","VI","VI_UNCONFIRMED","PHASE_UNKNOWN","HALTED","UNKNOWN_HALT","PHASE_CONFLICT","STATUS_EXPIRED").contains(state)) {
                    var vi = switch(state) {
                        case "VI" -> KrxMarketEvidence.Vi.ACTIVE;
                        case "VI_UNCONFIRMED","PHASE_UNKNOWN","HALTED","UNKNOWN_HALT" -> KrxMarketEvidence.Vi.UNKNOWN;
                        default -> KrxMarketEvidence.Vi.RELEASED;
                    };
                    var phase = state.equals("PHASE_CONFLICT") ? KrxMarketEvidence.Phase.AUCTION
                            : state.equals("PHASE_UNKNOWN") ? KrxMarketEvidence.Phase.UNKNOWN : KrxMarketEvidence.Phase.CONTINUOUS;
                    observation = new KrxMarketEvidence.Observation(KrxMarketEvidence.Origin.SYNTHETIC,"SYNTHETIC",
                            "KRX",symbol,feed.generation(),state.equals("STATUS_EXPIRED")?now-21000:now,now,
                            phase,state.equals("HALTED") ? KrxMarketEvidence.Halt.HALTED : state.equals("UNKNOWN_HALT") ? KrxMarketEvidence.Halt.UNKNOWN : KrxMarketEvidence.Halt.CLEAR,vi);
                }
                if(state.equals("NO_DATA")) return;
                if(state.equals("STALE")) {session=new SessionEvidence("CONTINUOUS_NO_VI","SYNTHETIC_SCHEDULE",DAY,now-21000,feed.generation());return;}
                var asks=new ArrayList<Map<String,Long>>();var bids=new ArrayList<Map<String,Long>>();
                for(int i=0;i<10;i++){asks.add(Map.of("price",ask+i,"quantity",size));bids.add(Map.of("price",bid-i,"quantity",size));}
                String halt = state.equals("HALTED")?"Y":state.equals("UNKNOWN_HALT")?"?":"N";
                var codes = new KisFrameParser.TradeCodes("",halt,"","","","");
                feed.accept(new KisFrameParser.Event(symbol,now,mark,0,0,++volume,
                        halt.equals("Y")?"HALTED":halt.equals("N")?"OPEN":"UNKNOWN",null,1,codes),now);
                feed.accept(new KisFrameParser.Event(symbol,now,0,0,0,0,"UNKNOWN",Map.of("askLevels",asks,"bidLevels",bids),0),now);
                if(observation!=null)feed.observeSimulation(observation);
            }
        }
        String control(){ synchronized(feed){return appliedControl;} }
        Map<String,Object> chart(String interval) {
            if(!Set.of("1m","1d").contains(interval))throw new IllegalArgumentException();
            var bars=new ArrayList<Map<String,Object>>();
            synchronized(feed){
                if(interval.equals("1m")){
                    for(var b:feed.minuteBars())bars.add(synthetic(b));
                }else{
                    var date=DAY;
                    while(bars.size()<240){
                        date=date.minusDays(1); if(date.getDayOfWeek().getValue()>5)continue;
                        long t=date.atStartOfDay(SEOUL).toInstant().toEpochMilli(),p=70000+date.getDayOfMonth()*10L;
                        bars.add(synthetic(new KisBars.Bar(t,p,p+50,p-30,p+10,1000L,true)));
                    }
                    Collections.reverse(bars);
                }
                return Map.of("mode","PAPER_FIXTURE","source","PAPER_FIXTURE","code",symbol,"generation",feed.generation(),
                        "interval",interval,"status",bars.isEmpty()?"EMPTY":"OK","bars",bars);
            }
        }
        private Map<String,Object> synthetic(KisBars.Bar bar){
            var result=new LinkedHashMap<>(bar.json());
            result.put("provenance","SIMULATED");result.put("volumeProvenance","SIMULATED");
            return result;
        }
    }

    @RestController @Profile("paper-b-fixture")
    static class Chart {
        private final FixtureMarket market;
        Chart(FixtureMarket market){this.market=market;}
        @GetMapping("/api/paper/fixture-control") Map<String,String> control(){ return Map.of("id",market.control()); }
        @GetMapping("/api/paper/fixture-chart") Map<String,Object> chart(@RequestParam String interval,@RequestParam String code){
            if (!(market.authority(code) instanceof FixtureMarket lane)) throw new IllegalArgumentException();
            return lane.chart(interval);
        }
    }
}
