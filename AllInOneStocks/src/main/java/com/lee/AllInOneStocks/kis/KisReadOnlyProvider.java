package com.lee.AllInOneStocks.kis;
import com.lee.AllInOneStocks.service.KisAuthService;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
@Service
public class KisReadOnlyProvider implements MarketDataProvider {
 private final Clock clock;private final KisTransport transport;private final KisAuthService auth;private final KisReadOnlyConfig config;
 private final ReentrantLock lock=new ReentrantLock();private final Map<String,Map<String,Object>> cache=new HashMap<>();private final Map<String,Long> cachedAt=new HashMap<>();
 private final MarketReads reads = new MarketReads();
 @jakarta.annotation.PreDestroy public void closeReads(){reads.close();}
 private final String generation=UUID.randomUUID().toString();
 @org.springframework.beans.factory.annotation.Autowired
 public KisReadOnlyProvider(KisTransport t,KisAuthService a,KisReadOnlyConfig c){this(t,a,c,Clock.systemUTC());}
 public KisReadOnlyProvider(KisTransport t,KisAuthService a,KisReadOnlyConfig c,Clock k){transport=t;auth=a;config=c;clock=k;}
 private Map<String,String> query(String code){if(!config.permitsQuote(code))throw new IllegalArgumentException("Symbol not enabled");return new HashMap<>(Map.of("FID_COND_MRKT_DIV_CODE","J","FID_INPUT_ISCD",code));}
 private JsonNode get(KisTransport.Operation op,Map<String,String> q){return transport.call(op,q,Map.of(),auth.getAccessToken());}
 public Map<String,Object> status(){
  var m=new LinkedHashMap<String,Object>(transport.status());m.put("operations",transport.diagnostics());
  m.put("gateA",config.gateA);m.put("provider","KIS");m.put("symbol",config.symbol);m.put("readOnly",true);m.put("orderEnabled",false);
  if(config.continuousPaper){
   var session=transport.reviewedSession();
   m.put("marketState",session.name());m.put("tradingDayConfirmed",session!=KrxSessionPolicy.Session.UNKNOWN_DAY && session!=KrxSessionPolicy.Session.HOLIDAY);
  }else{m.put("marketState",KisBars.market(clock.millis()));m.put("tradingDayConfirmed",false);}
  return m;
 }
 public Map<String,Object> snapshot(String code){legacy(code);return cached("snapshot",5000,()->loadSnapshot(code));}
 private Map<String,Object> loadSnapshot(String code){
  var q=query(code);var p=get(KisTransport.Operation.PRICE,q).path("output");var b=get(KisTransport.Operation.BOOK,q).path("output1");
  if(config.multiSymbol){checkEcho(p,code);checkEcho(b,code);}
  if(p.has("stck_shrn_iscd")&&!code.equals(p.path("stck_shrn_iscd").asText()))throw new IllegalArgumentException("Symbol mismatch");
  long price=KisBars.positive(p,"stck_prpr"),volume=KisBars.number(p,"acml_vol");if(volume<0||volume>9007199254740991L)throw new IllegalArgumentException("Invalid volume");
  new KisBars.Bar(clock.millis(),KisBars.positive(p,"stck_oprc"),KisBars.positive(p,"stck_hgpr"),KisBars.positive(p,"stck_lwpr"),price,volume,false);
  var m=new LinkedHashMap<String,Object>();m.put("code",code);m.put("price",price);m.put("open",KisBars.positive(p,"stck_oprc"));m.put("high",KisBars.positive(p,"stck_hgpr"));m.put("low",KisBars.positive(p,"stck_lwpr"));m.put("change",KisBars.number(p,"prdy_vrss"));
  double rate=Double.parseDouble(p.path("prdy_ctrt").asText());if(!Double.isFinite(rate))throw new IllegalArgumentException("Invalid rate");m.put("rate",rate);m.put("cumulativeVolume",volume);
  List<Map<String,Long>> asks=new ArrayList<>(),bids=new ArrayList<>();for(int i=1;i<=10;i++){long ap=KisBars.number(b,"askp"+i),bp=KisBars.number(b,"bidp"+i),aq=KisBars.number(b,"askp_rsqn"+i),bq=KisBars.number(b,"bidp_rsqn"+i);if(ap<0||bp<0||aq<0||bq<0||Math.max(Math.max(ap,bp),Math.max(aq,bq))>9007199254740991L)throw new IllegalArgumentException("Invalid book");asks.add(Map.of("price",ap,"quantity",aq));bids.add(Map.of("price",bp,"quantity",bq));}
  m.put("askLevels",asks);m.put("bidLevels",bids);m.put("sourceTime",null);m.put("bookBusinessTime",b.path("aspr_acpt_hour").asText(""));m.put("receivedAt",clock.millis());m.put("kind","REST_SNAPSHOT_NOT_TRADE");m.put("holding",MarketInformation.holding(p,code,clock.millis()));m.put("source","SYNTHETIC".equals(config.displaySource()) ? "SYNTHETIC" : "KIS_"+config.environment);m.put("status","OK");return m;
 }
 public Map<String,Object> history(String code,String interval){legacy(code);if(config.gateA)throw new KisTransport.Failure("HISTORY_BUDGET_ZERO");if(!Set.of("1d","1m").contains(interval))throw new IllegalArgumentException("Invalid interval");return cached("history:"+interval,60000,()->loadHistory(code,interval,interval.equals("1d")?3:4));}
 private Map<String,Object> loadHistory(String code,String interval,int pages){
  boolean daily=interval.equals("1d");long now=clock.millis();LocalDate today=Instant.ofEpochMilli(now).atZone(KisBars.SEOUL).toLocalDate(),start=daily?today.minusDays(550):today,end=today;
  String cursor=Instant.ofEpochMilli(now).atZone(KisBars.SEOUL).toLocalTime().isAfter(LocalTime.of(15,30))?"153000":Instant.ofEpochMilli(now).atZone(KisBars.SEOUL).format(DateTimeFormatter.ofPattern("HHmmss"));
  TreeMap<Long,KisBars.Bar> bars=new TreeMap<>();
  for(int page=0;page<pages;page++){
   var q=query(code);if(daily){q.put("FID_INPUT_DATE_1",start.format(DateTimeFormatter.BASIC_ISO_DATE));q.put("FID_INPUT_DATE_2",end.format(DateTimeFormatter.BASIC_ISO_DATE));q.put("FID_PERIOD_DIV_CODE","D");q.put("FID_ORG_ADJ_PRC","0");}
   else {if(cursor.compareTo("090000")<0)break;q.put("FID_INPUT_HOUR_1",cursor);q.put("FID_PW_DATA_INCU_YN","N");q.put("FID_ETC_CLS_CODE","");}
   var response=get(daily?KisTransport.Operation.DAILY:KisTransport.Operation.MINUTE,q);
   var rows=response.path("output2");
   if(config.multiSymbol){checkEcho(response.path("output1"),code);for(var row:rows)checkEcho(row,code);}
   var parsed=KisBars.parse(rows,daily,start,end,now);if(parsed.isEmpty())break;
   int before=bars.size();for(var bar:parsed){var prior=bars.putIfAbsent(bar.time(),bar);if(prior!=null&&!prior.equals(bar))throw new IllegalArgumentException("History overlap conflict");}
   if(bars.size()==before)throw new IllegalArgumentException("History did not advance");
   if(bars.size()>=(daily?240:120))break;
   var oldest=Instant.ofEpochMilli(parsed.get(0).time()).atZone(KisBars.SEOUL);
   if(daily){var next=oldest.toLocalDate().minusDays(1);if(!next.isBefore(end)||next.isBefore(start))break;end=next;}
   else {String next=oldest.toLocalTime().minusSeconds(1).format(DateTimeFormatter.ofPattern("HHmmss"));if(next.compareTo(cursor)>=0)throw new IllegalArgumentException("Minute cursor stalled");cursor=next;}
  }
  var list=new ArrayList<>(bars.values());if(list.size()>240)list=new ArrayList<>(list.subList(list.size()-240,list.size()));
  boolean synthetic = "SYNTHETIC".equals(config.displaySource());
  var m=new LinkedHashMap<String,Object>();
  m.put("code",code);
  m.put("mode","LIVE");
  m.put("source",synthetic ? "SYNTHETIC" : "LIVE");
  m.put("provider",synthetic ? "SYNTHETIC" : "KIS_"+config.environment);
  m.put("interval",interval);m.put("generation",generation);m.put("status",list.isEmpty()?"EMPTY":"OK");m.put("bars",list.stream().map(KisBars.Bar::json).toList());m.put("sma",daily?KisBars.sma(list):Map.of());m.put("sufficientForSma120",daily&&list.size()>=120);m.put("adjustment",daily?"KIS_ADJUSTED_0":"INTRADAY_RAW");m.put("storage","PROCESS_MEMORY");m.put("volumeSemantics","PROVIDER_INTERVAL_SHARES");m.put("coverage",daily?"MAX_240_TRADING_DAYS_WITH_WARMUP":"TODAY_ONLY_MAX_120_BARS");m.put("receivedAt",now);return m;
 }
 static void checkEcho(JsonNode row,String code) {
  if(row.has("stck_shrn_iscd") && !code.equals(row.path("stck_shrn_iscd").asText()))
   throw new IllegalArgumentException("Symbol mismatch");
 }
 private void legacy(String code){
  if(config.multiSymbol)throw new KisTransport.Failure("SINGLE_SYMBOL_SESSION_REQUIRED");
  query(code);
 }
 public Map<String,Object> detail(String code,String market,String type){
  if(!config.multiSymbol||!config.permitsQuote(code))throw new KisTransport.Failure("NOT_IN_SESSION");
  config.configured();if(!transport.displayActive())throw new KisTransport.Failure("SESSION_ENDED");
  var kind=switch(type){case "snapshot"-> MarketReads.Kind.SNAPSHOT;case "1d"-> MarketReads.Kind.DAILY;
    case "1m"-> MarketReads.Kind.MINUTE;default->throw new IllegalArgumentException("Invalid read type");};
  var day=LocalDate.now(clock.withZone(KisBars.SEOUL));
  var key=new MarketReads.Key(config.environment,market,code,kind,day);
  var data=reads.get(key,()->{
   if(config.continuousPaper && kind==MarketReads.Kind.SNAPSHOT && !transport.streamActive())
    throw new KisTransport.Failure("OUTSIDE_CONTINUOUS_SESSION");
   var result=new LinkedHashMap<>(kind==MarketReads.Kind.SNAPSHOT?loadSnapshot(code):loadHistory(code,type,kind==MarketReads.Kind.DAILY?2:1));
   result.put("market",market);result.put("venue","KRX");result.put("environment",config.environment);
   result.put("requestDay",day.toString());
   if(kind!=MarketReads.Kind.SNAPSHOT)result.put("coverage",kind==MarketReads.Kind.DAILY?"MAX_TWO_PROVIDER_PAGES":"ONE_PROVIDER_PAGE");
   return java.util.Collections.unmodifiableMap(result);
  });
  if(!transport.displayActive())throw new KisTransport.Failure("SESSION_ENDED");
  return data;
 }
 private record Observation(List<MarketInformation.Index> rows,long at) {}
 private final Map<String,Observation> lastGood=new java.util.concurrent.ConcurrentHashMap<>();
 private final Map<String,Long> attempts=new java.util.concurrent.ConcurrentHashMap<>();

 public Map<String,Object> information(String group,KrxSessionPolicy calendar) {
  boolean sectors="sectors".equals(group);
  if(!sectors && !MarketInformation.INDICES.containsKey(group)) throw new IllegalArgumentException("Unknown index");
  var result=new LinkedHashMap<String,Object>();
  result.put("group",group);
  result.put("source",config.displaySource());
  result.put("session",calendar.at(clock.millis()).name());
  result.put("basisDate",null);
  result.put("rows",List.of());
  if (!config.enabled || !config.multiSymbol || config.informationBudget==0 || !transport.displayActive()) {
   result.put("status",config.enabled && config.informationBudget>0 ? "SESSION_UNAVAILABLE" : "PROVIDER_OFF");
   return result;
  }
  var key=new MarketReads.Key(config.environment,"KRX",group,MarketReads.Kind.INFORMATION,LocalDate.now(clock.withZone(KisBars.SEOUL)));
  try {
   reads.get(key,()->{
    long now=clock.millis();
    if (now-attempts.getOrDefault(group,0L)<30_000) throw new KisTransport.Failure("BACKOFF");
    attempts.put(group,now);
    config.configured();
    var rows=sectors ? MarketInformation.sectors(get(KisTransport.Operation.SECTORS, MarketInformation.SECTOR_QUERY).path("output2"))
        : List.of(MarketInformation.index(get(KisTransport.Operation.INDEX,Map.of("FID_COND_MRKT_DIV_CODE","U","FID_INPUT_ISCD",group)).path("output"),group,MarketInformation.INDICES.get(group)));
    lastGood.put(group,new Observation(rows,clock.millis()));
    return Map.of("group",group);
   });
   result.put("status","OBSERVED");
  } catch(KisTransport.Failure|IllegalArgumentException failure) {
   result.put("status","UNAVAILABLE");
   result.put("reason",failure instanceof KisTransport.Failure ? failure.getMessage() : "INVALID_RESPONSE");
  }
  if (!transport.displayActive()) {result.put("status","SESSION_UNAVAILABLE");return result;}
  result.put("attemptedAt",attempts.get(group));
  var good=lastGood.get(group);
  if (good!=null && clock.millis()-good.at()<=900_000) {
   result.put("rows",good.rows());result.put("observedAt",good.at());
   if (!"OBSERVED".equals(result.get("status"))) result.put("status","STALE");
  }
  return result;
 }
 public Map<String,Object> marketCheck(KisTransport.Operation op,KrxSessionPolicy calendar){
  if(config.gateB)throw new KisTransport.Failure("GATE_B_BUDGET_ZERO");
  config.checkGateDay(clock);
  LocalDate day=LocalDate.now(clock.withZone(KisBars.SEOUL));
  if(op==KisTransport.Operation.VI_HISTORY && calendar.at(clock.millis())==KrxSessionPolicy.Session.UNKNOWN_DAY)throw new KisTransport.Failure("UNREVIEWED_DAY");
  return cached("gate:"+op+":"+day,600000,()->{
   var ticket=op==KisTransport.Operation.HOLIDAY?calendar.beginCheck(config.environment,clock.millis()):null;
   try{
   var page=get(op,KisTransport.statusQuery(op,day.format(DateTimeFormatter.BASIC_ISO_DATE)));
   var summary=new LinkedHashMap<String,Object>();
   summary.put("date",day);summary.put("executionApproved",false);summary.put("currentVi","UNKNOWN");
   if(op==KisTransport.Operation.HOLIDAY){
    var flags=KisStatusContracts.dayFlags(page,day);
    summary.put("flags",flags);
    var session=calendar.at(clock.millis());
    if(ticket!=null && ticket.review().day().equals(day))calendar.completeCheck(ticket,clock.millis(),flags.get("opnd_yn"));
    summary.put("reviewAgreement",session==KrxSessionPolicy.Session.UNKNOWN_DAY?"UNREVIEWED":
      flags.get("opnd_yn")== (session!=KrxSessionPolicy.Session.HOLIDAY)?"MATCH":"CONFLICT");
   }else{
    var events=KisStatusContracts.viHistory(page,day,config.symbol);
    summary.put("events",events.size());summary.put("withRelease",events.stream().filter(e->e.released().isPresent()).count());
    summary.put("target",events.isEmpty()?"EMPTY_HISTORY":"MATCH");
   }
   summary.put("format","VALID");transport.validation(op,"FORMAT_VALID");return summary;
   }catch(IllegalArgumentException invalid){transport.validation(op,"INVALID_TARGET_OR_FORMAT");throw invalid;}
   finally{calendar.endCheck(ticket);}
  });
 }
 private Map<String,Object> cached(String key,long ttl,java.util.function.Supplier<Map<String,Object>> load){
  config.configured();if(!transport.active())throw new KisTransport.Failure("SESSION_ENDED");
  if(!lock.tryLock())throw new KisTransport.Failure("REQUEST_IN_PROGRESS");
  try{long now=clock.millis();if(cache.containsKey(key)&&now-cachedAt.get(key)<ttl)return cache.get(key);var result=load.get();cache.put(key,result);cachedAt.put(key,now);return result;}finally{lock.unlock();}
 }
}
