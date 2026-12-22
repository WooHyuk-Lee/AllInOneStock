package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonParser;
import jakarta.annotation.PreDestroy;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;

/** One operator-approved, container-bound local session. All durable files live outside the JAR. */
@Component
public class PaperGateB {
    public record Permit(UUID id, LocalDate day, Instant start, Instant end, String environment,
                         String market, String symbol, String policy, String container, String image,
                         String jarSha256, String mysqlUuid, UUID account, String rightsScope,
                         String calendarContinuity, int snapshots) {}
    public record MultiPermit(Permit session, Map<String,Set<String>> directions, int quantity, int maxFills) {}
    public record ContinuityPermit(MultiPermit grant,String profile,Map<String,Integer> dailyCaps,
                                   int spacingMillis,int authCooldownMillis) {}
    public record DayLimits(Map<String,Integer> caps,int spacingMillis,int authCooldownMillis) {}
    private final Map<String,RestrictionJournal> journals=new HashMap<>();
    private ProviderDayBudget dayBudget;
    private ContinuousPaper service;
    private boolean daySession;
    private KisReadOnlyConfig.FinalProfile finalProfile=KisReadOnlyConfig.FinalProfile.NONE;
    public record FinalBinding(String project,String mysqlUuid,UUID account,String image,String jarSha256) {}
    private final Map<String,Integer> sessionAttempts=new HashMap<>();
    private volatile String stopReason;
    private volatile MultiPermit multi;
    private volatile String generation;
    private final Set<String> finalGenerations=new HashSet<>();
    private final Set<String> firstClaims = new HashSet<>();
    private static final Set<String> PAIR=Set.of("005930","000660");
    private static final Set<String> UNSAFE_FLAGS=Set.of("market.live.orders-enabled","market.crawler.enabled",
            "kis.websocket.enabled","insights.public-enabled","insights.naver-enabled","insights.fred-enabled","insights.ecos-enabled");
    private final Clock clock;
    private final Path ledger;
    private volatile Permit permit;
    private volatile boolean ended;
    private FileChannel channel;
    private FileLock lock;

    @org.springframework.beans.factory.annotation.Autowired
    public PaperGateB(KisReadOnlyConfig config, Environment env, JdbcTemplate db, KisFeed feed, ObjectMapper mapper) {
        this(Clock.systemUTC(),Path.of("/run/gate-b-ledger"));
        if (!config.gateB && !config.multiExecution) return;
        try {
            if (config.multiExecution && (!"PAPER".equals(env.getProperty("service.surface")) ||
                    !PAIR.equals(Set.of(env.getProperty("paper.financial-symbols","").split(",",-1))))) return;
            if (UNSAFE_FLAGS.stream().filter(k->!config.continuousPaper || !k.startsWith("insights.")).anyMatch(k->env.getProperty(k,Boolean.class,false))
                    || !"DEMO".equals(env.getProperty("market.mode")) || env.getActiveProfiles().length!=0
                    || !"QUOTE_SIMULATION".equals(env.getProperty("paper.policy"))) return;
            if (config.continuousPaper) {
                if (!ledger.toString().equals(config.controlDir)) throw invalid();
                armService(config,feed,db,mapper,Path.of("/run/paper-origin"),Path.of("/run/paper-review"),
                        Path.of("/app/app.jar"),env.getProperty("paper.gate-b.image",""),System.getenv("HOSTNAME"));
                return;
            }
            arm(config,feed,db,mapper,Path.of("/run/gate-b/approval.json"),Path.of("/app/app.jar"),
                    System.getenv("HOSTNAME"),env.getProperty("paper.gate-b.image",""));
        } catch(Exception invalid) {
            close();
            org.slf4j.LoggerFactory.getLogger(PaperGateB.class).warn("Gate B approval unavailable");
        }
    }

    PaperGateB(Clock clock,Path ledger) { this.clock=clock; this.ledger=ledger; }

    void arm(KisReadOnlyConfig config,KisFeed feed,JdbcTemplate db,ObjectMapper mapper,Path file,Path jar,
             String container,String image) throws Exception {
        config.checkGateDay(clock);
        config.configured();
        if((config.multiExecution ? !config.multiSymbol || !config.dayOperation && config.budget!=4 : !config.gateB || config.budget!=2) || !config.websocket || !config.plaintext
                || !ledger.toString().equals(config.controlDir) || !config.dayOperation && config.seconds>600) throw invalid();
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) || Files.size(file)>4096) throw invalid();
        var reader=mapper.copy().findAndRegisterModules().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                        DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES);
        byte[] bytes=Files.readAllBytes(file);
        ContinuityPermit continuity=config.quoteContinuity?reader.readValue(bytes,ContinuityPermit.class):null;
        if(!Files.notExists(ledger.resolve("final-transfer.sealed")) ||
                !Files.notExists(ledger.resolve("final-registration.pending")))throw invalid();
        finalProfile=config.finalProfile;
        boolean bounded=finalProfile!=KisReadOnlyConfig.FinalProfile.NONE;
        boolean observation=finalProfile==KisReadOnlyConfig.FinalProfile.FINAL_LIVE_A;
        String profile=bounded?finalProfile.name():config.dayOperation?"REVIEWED_TRADING_DAY":"REMAINDER_600";
        if(continuity!=null && !profile.equals(continuity.profile()))throw invalid();
        MultiPermit requested=continuity!=null?continuity.grant():config.multiExecution ? reader.readValue(bytes,MultiPermit.class) : null;
        if(bounded && (requested==null || requested.quantity()!=1 || requested.maxFills()!=(observation?0:4)
                || !requested.directions().equals(Map.of("005930",Set.of("BUY","SELL"),"000660",Set.of("BUY","SELL")))))throw invalid();
        if (requested!=null && (!requested.directions().keySet().equals(PAIR) || requested.quantity()<1 || !config.dayOperation && requested.quantity()!=1
                || requested.directions().values().stream().anyMatch(s->s.isEmpty() || !Set.of("BUY","SELL").containsAll(s))
                || requested.maxFills()<(observation?0:1) || !config.dayOperation && requested.maxFills()>requested.directions().values().stream().mapToInt(Set::size).sum())) throw invalid();
        if(continuity!=null && !config.dayOperation && (!continuity.dailyCaps().isEmpty() || continuity.spacingMillis()!=1000
                || continuity.authCooldownMillis()!=0 || requested.maxFills()!=3 ||
                !requested.directions().equals(Map.of("005930",Set.of("SELL"),"000660",Set.of("BUY","SELL")))))throw invalid();
        var grant=requested==null ? reader.readValue(bytes,Permit.class) : requested.session();
        Path binding=ledger.resolve("final-binding.json");
        if(bounded){
            var expected=new FinalBinding("aio-paper-final-06c",grant.mysqlUuid(),grant.account(),grant.image(),grant.jarSha256());
            if(!Files.isRegularFile(binding,LinkOption.NOFOLLOW_LINKS) || Files.size(binding)>1024 ||
                    !expected.equals(reader.readValue(Files.readAllBytes(binding),FinalBinding.class)))throw invalid();
        }else if(!Files.notExists(binding))throw invalid();
        var now=clock.instant();
        if(!grant.id().toString().equals(config.gateSessionId) || !grant.day().toString().equals(config.gateDate)
                || !"REAL".equals(grant.environment()) || !"KRX".equals(grant.market()) || !(config.multiExecution ? "MULTI_KRX" : "005930").equals(grant.symbol())
                || !"QUOTE_SIMULATION".equals(grant.policy()) || !"LOCAL_DERIVED_FILLS".equals(grant.rightsScope())
                || !"REVIEWED_NO_OUTSTANDING_EXTERNAL_CHECK".equals(grant.calendarContinuity()) || grant.snapshots()!=(config.multiExecution ? 2 : 1)
                || !grant.image().matches("sha256:[0-9a-f]{64}") || !grant.image().equals(image)
                || !grant.container().matches("[0-9a-f]{12}") || !grant.container().equals(container)
                || !inWindow(grant,now) || Duration.between(grant.start(),grant.end()).compareTo(Duration.ofSeconds(config.seconds))>0
                || !grant.day().equals(grant.start().atZone(KisBars.SEOUL).toLocalDate())
                || !grant.day().equals(grant.end().minusNanos(1).atZone(KisBars.SEOUL).toLocalDate())
                || feed.calendar().at(grant.start().toEpochMilli())!=KrxSessionPolicy.Session.CONTINUOUS
                || feed.calendar().at(grant.end().minusMillis(1).toEpochMilli())!=KrxSessionPolicy.Session.CONTINUOUS) throw invalid();
        try(var input=Files.newInputStream(jar)) {
            var digest=MessageDigest.getInstance("SHA-256");
            try(var stream=new java.security.DigestInputStream(input,digest)){stream.transferTo(java.io.OutputStream.nullOutputStream());}
            if(!HexFormat.of().formatHex(digest.digest()).equals(grant.jarSha256()))throw invalid();
        }
        // One stable host ledger is paired with one persistent, dedicated MySQL instance.
        String server=db.queryForObject("SELECT @@server_uuid",String.class);
        if(!grant.mysqlUuid().equals(server) || !server.equals(Files.readString(ledger.resolve("mysql.uuid")).trim())
                || !"allinone_demo".equals(db.queryForObject("SELECT DATABASE()",String.class))
                || db.queryForObject("SELECT COUNT(*) FROM paper_accounts WHERE account_id=?",Integer.class,grant.account().toString())!=1
                || feed.scheduleDecision("REAL",clock.millis()).denial()!=null) throw invalid();
        channel=FileChannel.open(ledger.resolve("backend.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
        lock=channel.tryLock();
        if(lock==null)throw invalid();
        if(!config.quoteContinuity && (PAIR.stream().anyMatch(s->!Files.notExists(ledger.resolve("restrictions-REAL-"+s+".sha256")))
                || Integer.valueOf(1).equals(db.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='paper_restriction_events'",Integer.class))
                && db.queryForObject("SELECT COUNT(*) FROM paper_restriction_events WHERE environment='REAL'",Long.class)>0))
            throw invalid();
        boolean remainder=continuity!=null && !config.dayOperation;
        if(remainder && (db.queryForObject("SELECT COUNT(*) FROM paper_fills WHERE account_id=?",Long.class,grant.account().toString())!=1
                || db.queryForObject("""
                    SELECT COUNT(*) FROM paper_accounts a JOIN paper_fills f USING(account_id)
                    JOIN paper_positions p ON a.account_id=p.account_id AND p.symbol=f.symbol
                    WHERE a.account_id=? AND f.symbol='005930' AND f.side='BUY' AND f.quantity=1
                    AND p.shares=1 AND p.cost_basis=f.gross+f.fee AND a.cash+p.cost_basis=50000000
                    AND f.execution_policy='QUOTE_SIMULATION' AND f.feed_environment='REAL'
                    """,Long.class,grant.account().toString())!=1))throw invalid();
        daySession=config.dayOperation;
        if(config.quoteContinuity){
            var policyFile=ledger.resolve("budget-"+grant.day()+".json");
            DayLimits policy=null;
            if(!Files.notExists(policyFile)){
                if(!Files.isRegularFile(policyFile,LinkOption.NOFOLLOW_LINKS) || Files.size(policyFile)>2048)throw invalid();
                policy=reader.readValue(Files.readAllBytes(policyFile),DayLimits.class);
            }
            if(daySession){
                var reviewed=new DayLimits(continuity.dailyCaps(),continuity.spacingMillis(),continuity.authCooldownMillis());
                if(policy!=null && !policy.equals(reviewed))throw invalid();
                policy=reviewed;
            } else if(policy==null && db.queryForObject("SELECT COUNT(*) FROM paper_provider_budget WHERE trade_day=?",Integer.class,grant.day())>0)
                throw invalid();
            if(policy!=null){
                dayBudget=new ProviderDayBudget(db,grant.day(),policy.caps(),policy.spacingMillis(),policy.authCooldownMillis());
                if(bounded)dayBudget.verifyFinalWitness(ledger);
                if(Files.notExists(policyFile))Files.write(policyFile,reader.writeValueAsBytes(policy),StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE,StandardOpenOption.SYNC);
            }
        }
        if(daySession){
            if((bounded?config.budget>continuity.dailyCaps().get("REST"):config.budget!=continuity.dailyCaps().get("REST")) || config.multiMaxConnections>continuity.dailyCaps().get("CONNECT")
                    || continuity.dailyCaps().get("REGISTER")<6)throw invalid();
        }
        Files.createFile(ledger.resolve("paper-"+grant.id()+".used"));
        // No fresh start exception for a previously claimed REAL feed.
        if (requested!=null) {
            for (String symbol:PAIR) {
                db.update("INSERT INTO paper_quote_sessions(environment,symbol,claimed) VALUES('REAL',?,FALSE) ON DUPLICATE KEY UPDATE symbol=VALUES(symbol)",symbol);
                if (db.update("UPDATE paper_quote_sessions SET claimed=TRUE WHERE environment='REAL' AND symbol=? AND claimed=FALSE",symbol)==1) firstClaims.add(symbol);
                if(config.quoteContinuity){
                    var journal=new RestrictionJournal(db,ledger,"REAL",symbol,!bounded && firstClaims.contains(symbol),clock.millis());
                    journals.put(symbol,journal);
                    if("RESTRICTION_UNVERIFIED".equals(journal.denial()))throw invalid();
                }
            }
            multi=requested;
        } else {
        boolean first=db.update("UPDATE paper_quote_sessions SET claimed=TRUE WHERE environment='REAL' AND symbol='005930' AND claimed=FALSE")==1;
        feed.beginSimulation(first);
        }
        permit=grant;
    }
    void armService(KisReadOnlyConfig config,KisFeed feed,JdbcTemplate db,ObjectMapper mapper,Path origin,
                    Path reviews,Path jar,String image,String hostname) throws Exception {
        config.configured();
        if (!config.continuousPaper) throw invalid();
        channel=FileChannel.open(ledger.resolve("backend.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
        lock=channel.tryLock();
        if (lock==null) throw invalid();
        var verified=ContinuousPaper.bind(ledger,origin,reviews,jar,config,image,clock,db,feed.calendar(),mapper,hostname);
        for (String symbol:PAIR) {
            if (db.queryForObject("SELECT COUNT(*) FROM paper_quote_sessions WHERE environment='REAL' AND symbol=? AND claimed=TRUE",Integer.class,symbol)!=1) throw invalid();
            var journal=new RestrictionJournal(db,ledger,"REAL",symbol,false,clock.millis(),true);
            journals.put(symbol,journal);
            if ("RESTRICTION_UNVERIFIED".equals(journal.denial())) throw invalid();
        }
        service=verified;
    }
    boolean streamActive(){return service!=null && !ended && service.marketOpen();}
    int serviceRestLimit(){return service==null || ended?0:service.restLimit();}
    KrxSessionPolicy.Session reviewedSession(){return service==null?KrxSessionPolicy.Session.UNKNOWN_DAY:service.session();}
    private static IllegalStateException invalid(){return new IllegalStateException("GATE_B_DENIED");}
    private static boolean inWindow(Permit p,Instant t){return !t.isBefore(p.start()) && t.isBefore(p.end());}

    public boolean active() {
        if (service!=null) return !ended && service.available();
        var p=permit;
        if(p==null || ended) return false;
        if(!inWindow(p,clock.instant()) || !Files.notExists(ledger.resolve("stop-"+p.id())) ||
                !Files.notExists(ledger.resolve("final-transfer.sealed"))) end();
        return !ended;
    }
    public boolean allowsAccount(String account){return active() && (service!=null ? service.allowsAccount(account) : permit.account().toString().equals(account));}
    public boolean multiArmed(){return multi!=null || service!=null;}
    boolean firstClaim(String code){return firstClaims.contains(code);}
    synchronized void connection(String epoch) {
        if (service!=null) {service.connection(epoch);return;}
        if (multi==null || ended) return;
        if(finalProfile!=KisReadOnlyConfig.FinalProfile.NONE && !epoch.equals(generation)){
            int limit=finalProfile==KisReadOnlyConfig.FinalProfile.FINAL_LIVE_A?2:1;
            boolean invalidTransition=epoch.isEmpty() ? generation!=null && limit==1
                    : generation!=null || finalGenerations.size()>=limit || !finalGenerations.add(epoch);
            if(invalidTransition){generation=null;end();return;}
        }
        if (epoch.isEmpty()) {if (generation!=null && !daySession) end(); generation=null;return;}
        if (generation==null || daySession) generation=epoch;
        else if (!generation.equals(epoch)) end();
    }
    public boolean permits(String symbol,String epoch) {
        if (service!=null) return !ended && PAIR.contains(symbol) && service.permits(epoch);
        var approved=multi;
        return approved!=null && epoch!=null && epoch.equals(generation) && approved.directions().containsKey(symbol) && active();
    }
    public boolean orderAllowed(String account,String symbol,String side,int quantity,String epoch,JdbcTemplate db) {
        if (service!=null) return !ended && PAIR.contains(symbol) && quantity>0 && Set.of("BUY","SELL").contains(side) && service.orderAllowed(account,epoch);
        if(finalProfile==KisReadOnlyConfig.FinalProfile.FINAL_LIVE_A)return false;
        if (!permits(symbol,epoch) || !allowsAccount(account) || quantity<1 || quantity>multi.quantity()
                || !multi.directions().get(symbol).contains(side)) return false;
        if(daySession){
            long start=permit.day().atStartOfDay(KisBars.SEOUL).toInstant().toEpochMilli();
            if(finalProfile==KisReadOnlyConfig.FinalProfile.FINAL_LIVE_B && db.queryForObject("""
                    SELECT COUNT(*) FROM paper_fills WHERE account_id=? AND symbol=? AND side=?
                    AND decided_at>=? AND decided_at<?
                    """,Integer.class,account,symbol,side,start,start+86_400_000L)>0)return false;
            int count=db.queryForObject("SELECT COUNT(*) FROM paper_fills WHERE account_id=? AND decided_at>=? AND decided_at<?",
                Integer.class,account,start,start+86_400_000L);
            return count<multi.maxFills() && permits(symbol,epoch);
        }
        // PaperTrading calls this after locking the one approved virtual account.
        int count=db.queryForObject("SELECT COUNT(*) FROM paper_fills WHERE account_id=? AND generation=?",Integer.class,account,epoch);
        int used=db.queryForObject("SELECT COUNT(*) FROM paper_fills WHERE account_id=? AND generation=? AND symbol=? AND side=?",Integer.class,account,epoch,symbol,side);
        return used==0 && count<multi.maxFills() && permits(symbol,epoch);
    }
    public void end(){ended=true;}
    RestrictionJournal restrictions(String symbol){return journals.get(symbol);}
    public String stopReason(){return service!=null && stopReason==null ? service.reason() : stopReason;}
    public void budgetBlocked(){stopReason="PROVIDER_BUDGET_BLOCKED";end();}
    synchronized void reserve(String kind){
        if (service!=null) {
            if (ended) throw invalid();
            try {service.reserve(kind);} catch (RuntimeException failure) {throw new KisTransport.Failure("PROVIDER_RESERVATION_DENIED");}
            return;
        }
        if(dayBudget==null)return;
        if(!active())throw invalid();
        try{
            if(finalProfile!=KisReadOnlyConfig.FinalProfile.NONE){
                int connections=finalProfile==KisReadOnlyConfig.FinalProfile.FINAL_LIVE_A?2:1;
                int cap=switch(kind){case "TOKEN","APPROVAL"->1; case "REST"->4; case "CONNECT"->connections;
                    case "REGISTER"->6*connections; default->throw invalid();};
                if(sessionAttempts.merge(kind,1,Integer::sum)>cap)throw invalid();
            }
            dayBudget.reserve(kind,clock.millis());
        }
        catch(RuntimeException failure){stopReason="PROVIDER_BUDGET_BLOCKED";end();throw new KisTransport.Failure(stopReason);}
    }
    int spacing(){return service!=null?service.spacing():dayBudget==null?1000:dayBudget.spacing();}
    @PreDestroy public synchronized void close(){
        end();
        if(service!=null)service.close();
        journals.values().forEach(RestrictionJournal::close);
        journals.clear();
        try {if(lock!=null)lock.release();}catch(java.io.IOException ignored){}
        try {if(channel!=null)channel.close();}catch(java.io.IOException ignored){}
    }
}
