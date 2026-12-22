package com.lee.AllInOneStocks.kis;
import com.lee.AllInOneStocks.global.websocket.KisFrameParser;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import java.util.*;
/** Isolated read-only channel. Never writes MarketDataService/Redis or order prices. */
@Service
public class KisFeed {
 private final SimpMessagingTemplate messages;private final KisReadOnlyConfig config;
 private final KrxSessionPolicy calendar;private final java.time.Clock clock;
 private final java.util.concurrent.ThreadPoolExecutor publisher;
 private final Set<String> ackChannels=new HashSet<>();
 private long sameSecondBooks,duplicateBooks;
 private long sequence,version;private String connectionEnvironment;
 private Map<String,Object> lastBook=Map.of();private Snapshot trade,book;
 private KisFrameParser.Event previousTrade;
 private final Map<String,Long> reasons=new LinkedHashMap<>();
 public record Snapshot(String code,String source,String environment,String generation,long sequence,
     long sourceTime,long receivedAt,long price,long cumulativeVolume,String halt,Map<String,Object> levels) {}
 public record State(String code,String environment,String generation,long version,String connection,
     Set<String> subscriptions,Snapshot trade,Snapshot book,String tradeFreshness,String bookFreshness,
     String continuity,KrxSessionPolicy.Session market) {}
 private String state="OFF",generation=UUID.randomUUID().toString();private long time=-1,cumulative=-1,bookTime=-1,accepted,rejected;private int acknowledgements;
 private final TreeMap<Long,KisBars.Bar> minutes=new TreeMap<>();
 // Fixed dimensions only: no payloads, keys or dynamically named metric labels.
 private final long startedAt=System.currentTimeMillis();private long endedAt,connections,attempts,disconnects,heartbeats,unsubscribeSent,minuteUpdates,minuteBoundaries;
 private KrxMarketEvidence.Observation lastStatus;
 private final QuoteSimulationGuard simulationGuard = new QuoteSimulationGuard();
 private RestrictionJournal restrictions;
 private Snapshot reference;
 synchronized void endReferenceSession(){reference=null;trade=null;book=null;previousTrade=null;minutes.clear();lastBook=Map.of();}
 synchronized void useRestrictions(RestrictionJournal journal){restrictions=Objects.requireNonNull(journal);}
 synchronized void uncertainEvent(long received){
  if(restrictions!=null)restrictions.veto(RestrictionJournal.UNRESOLVED,generation,received,received);
 }
 public synchronized void beginSimulation(boolean firstProcess){simulationGuard.begin(firstProcess,clock.millis());}
 public synchronized void observeSimulation(KrxMarketEvidence.Observation event){
  var state=snapshot();long now=clock.millis();
  if(restrictions!=null && QuoteSimulationGuard.matches(state,event)){
   int flags=(event.halt()==KrxMarketEvidence.Halt.HALTED?RestrictionJournal.HALT:0)
      |(event.vi()==KrxMarketEvidence.Vi.ACTIVE?RestrictionJournal.VI:0)
      |(event.phase()==KrxMarketEvidence.Phase.AUCTION?RestrictionJournal.AUCTION:0);
   if(flags!=0)restrictions.veto(flags,generation,now,Math.max(event.receivedAt(),Objects.requireNonNullElse(event.sourceTime(),0L)));
   else if(event.origin()!=KrxMarketEvidence.Origin.TRADE && ackChannels.contains("H0STMKO0") &&
       "CONTINUOUS_NO_VI".equals(KrxMarketEvidence.assess(state,event,now)))restrictions.released(generation,now,event.sourceTime());
  }
  simulationGuard.observe(state,event,now);
 }
 public synchronized String simulationDenial(KrxMarketEvidence.Observation event,long now){

  var tradeEvidence=marketObservation();
  if(tradeEvidence==null || tradeEvidence.halt()!=KrxMarketEvidence.Halt.CLEAR
     || !QuoteSimulationGuard.fresh(tradeEvidence,now))return "UNKNOWN_HALT";
  if(restrictions!=null){
   if(!ackChannels.contains("H0STMKO0"))return "STATUS_UNACKNOWLEDGED";
   return restrictions.denial();
  }
  return simulationGuard.denial(snapshot(),event,now);
 }
 private Map<String,String> statusCodes=Map.of();
 private static String label(String code){
  return code!=null&&code.matches("[A-Z0-9]{1,3}")?code:"UNKNOWN";
 }
 public KrxSessionPolicy calendar(){return calendar;}
 public PaperScheduleChecks.Decision scheduleDecision(String environment,long now){return calendar.scheduleDecision(environment,now);}
 private final long[][] counts=new long[4][6]; // trade/book/unknown: frames, declared, parsed, parseRejected, accepted, published
 private final long[][] drops=new long[4][5]; // symbol, future, stale, duplicate/order, processing
 private int channel(String tr){return "H0STCNT0".equals(tr)?0:"H0STASP0".equals(tr)?1:config.gateA&&"H0STMKO0".equals(tr)?3:2;}
 public synchronized void frame(String tr,int records){int c=channel(tr);counts[c][0]++;if(records>0&&records<=100)counts[c][1]+=records;}
 public synchronized void parsed(String tr,int records){counts[channel(tr)][2]+=records;}
 public synchronized void parseRejected(String tr){counts[channel(tr)][3]++;rejected++;}
 public synchronized void attempt(){attempts++;}
 public synchronized void heartbeat(){heartbeats++;}
 private Map<String,Object> shutdownReport=Map.of();
 public synchronized void recordShutdown(Map<String,Object> report){shutdownReport=Map.copyOf(report);}
 public synchronized void unsubscribed(){unsubscribeSent++;}
 public synchronized void processingRejected(String tr){drops[channel(tr)][4]++;rejected++;}
 private boolean drop(int c,int reason){drops[c][reason]++;rejected++;return false;}
 private Map<String,Object> telemetry(){
  var channels=new LinkedHashMap<String,Object>();String[] names={"trade","book","unknown","marketStatus"};
  for(int i=0;i<(config.gateA?names.length:3);i++)channels.put(names[i],Map.of("rawFrames",counts[i][0],"declaredRecords",counts[i][1],"parsedRecords",counts[i][2],"parseRejectedFrames",counts[i][3],"feedAccepted",counts[i][4],"stompPublished",counts[i][5],"drops",Map.of("symbol",drops[i][0],"future",drops[i][1],"stale",drops[i][2],"duplicateOrOrder",drops[i][3],"processing",drops[i][4])));
  var result=new LinkedHashMap<String,Object>();result.put("startedAt",startedAt);result.put("observedAt",System.currentTimeMillis());result.put("endedAt",endedAt);result.put("generation",generation);result.put("channels",channels);result.put("connectionAttempts",attempts);result.put("connections",connections);result.put("disconnects",disconnects);result.put("heartbeats",heartbeats);result.put("unsubscribeSent",unsubscribeSent);result.put("minuteUpdates",minuteUpdates);result.put("minuteBoundaries",minuteBoundaries);
  result.put("shutdown",shutdownReport);
  result.put("sameSecondBooksAccepted",sameSecondBooks);result.put("duplicateBooksRejected",duplicateBooks);
  for(var entry:Map.of("book",Optional.ofNullable(book),"trade",Optional.ofNullable(trade)).entrySet()){
   var snap=entry.getValue().orElse(null);
   result.put(entry.getKey()+"Freshness",freshness(snap,clock.millis()));
   if(snap!=null&&generation.equals(snap.generation()))result.put(entry.getKey()+"ReceiptLagMs",snap.receivedAt()-snap.sourceTime());
  }
  result.put("sequence",sequence);result.put("ackChannels",Set.copyOf(ackChannels));
  if(config.gateA){
   result.put("statusCodes",statusCodes);
   if(previousTrade!=null&&previousTrade.codes()!=null&&"CONNECTED".equals(state)){
    var codes=previousTrade.codes();
    result.put("tradeCodes",Map.of("operation",label(codes.operation()),"halt",label(codes.halt()),
      "hour",label(codes.hourClass()),"termination",label(codes.termination()),"market",label(codes.marketClass())));
   }
  }
  result.put("marketStatusObservation",statusObservation());return result;
 }
 private Map<String,Object> statusObservation(){
  var obs=lastStatus;
  return Map.of("received",obs!=null,"sourceTimeKnown",false,"currentVi","UNKNOWN","executionApproved",false,
   "receivedAt",obs==null?0L:obs.receivedAt(),"receiptFreshness",obs==null?"NO_DATA":clock.millis()-obs.receivedAt()>20000?"STALE":"RECENT",
   "halt",obs==null?"UNKNOWN":obs.halt().name(),"sourceFreshness","UNKNOWN");
 }
 public synchronized void statusEvents(List<KrxMarketEvidence.MarketEvent> events,long received,String epoch){
  for(var event:events){
   if(!config.gateA||!config.enabled||!epoch.equals(generation)||!"CONNECTED".equals(state)||!ackChannels.contains("H0STMKO0")){
    processingRejected("H0STMKO0");continue;
   }
   if(!config.symbol.equals(event.symbol())){drop(3,0);continue;}
   statusCodes=Map.of("operation",label(event.operatingCode()),"halt",label(event.halt()),
     "vi",label(event.viCode()),"exchange",label(event.exchange()));
   lastStatus=event.observed(connectionEnvironment,generation,received);
   if(lastStatus.halt()==KrxMarketEvidence.Halt.HALTED)simulationGuard.hold("HALTED",received);
   counts[3][4]++;
  }
 }
 public KisFeed(SimpMessagingTemplate m,KisReadOnlyConfig c){this(m,c,new KrxSessionPolicy(),java.time.Clock.systemUTC());}
 @org.springframework.beans.factory.annotation.Autowired
 public KisFeed(SimpMessagingTemplate m,KisReadOnlyConfig c,KrxSessionPolicy p){this(m,c,p,java.time.Clock.systemUTC(),true);}
 public KisFeed(SimpMessagingTemplate m,KisReadOnlyConfig c,KrxSessionPolicy p,java.time.Clock k){this(m,c,p,k,false);}
 public KisFeed(SimpMessagingTemplate m,KisReadOnlyConfig c,KrxSessionPolicy p,java.time.Clock k,boolean asynchronous){messages=m;config=c;calendar=p;clock=k;connectionEnvironment=c.environment;publisher=asynchronous?new java.util.concurrent.ThreadPoolExecutor(1,1,0,java.util.concurrent.TimeUnit.MILLISECONDS,new java.util.concurrent.ArrayBlockingQueue<>(256),r->{Thread t=new Thread(r,"kis-publication");t.setDaemon(true);return t;},new java.util.concurrent.ThreadPoolExecutor.AbortPolicy()):null;}
 // Financial lanes have no downstream publisher and never open a transport.
 KisFeed financialLane(String symbol) {
  var local = new KisReadOnlyConfig();
  local.symbol=symbol; local.environment=config.environment; local.enabled=config.enabled;
  local.quoteContinuity=config.quoteContinuity;
  return new KisFeed(null,local,calendar,clock,false);
 }
 synchronized void sharedConnection(String epoch,boolean firstClaim) {
  if(epoch.isEmpty()) { connection("DISCONNECTED"); return; }
  connection("CONNECTING");
  generation=epoch; trade=null; book=null;
  if(connections==0) beginSimulation(firstClaim);
  else simulationGuard.hold("RESTART_UNVERIFIED",clock.millis());
  connection("CONNECTED");
 }
 synchronized boolean acceptAcknowledged(String channel,KisFrameParser.Event event,long received,String epoch) {
  return ackChannels.contains(channel) && accept(event,received,epoch);
 }
 @jakarta.annotation.PreDestroy public void shutdownPublisher(){connection("STOPPED");if(publisher!=null)publisher.shutdownNow();}
 public int publicationQueueSize(){return publisher==null?0:publisher.getQueue().size();}
 private boolean publish(String destination,Map<String,Object> value,int channel){String epoch=generation;
  if(messages==null)return true;
  Runnable send=()->{synchronized(this){if(!epoch.equals(generation)||!state.equals("CONNECTED"))return;}
   try{messages.convertAndSend(destination,value);synchronized(this){counts[channel][5]++;}}
   catch(RuntimeException ex){synchronized(this){if(epoch.equals(generation)){state="PUBLICATION_FAILED";version++;reasons.merge("PUBLICATION_FAILED",1L,Long::sum);}}}
  };
  if(publisher==null){send.run();return state.equals("CONNECTED");}
  try{publisher.execute(send);return true;}catch(java.util.concurrent.RejectedExecutionException ex){state="PUBLICATION_OVERFLOW";version++;reasons.merge("PUBLICATION_OVERFLOW",1L,Long::sum);publisher.getQueue().clear();return false;}
 }
 public synchronized boolean singleRealConnection(){return connections==1 && "CONNECTED".equals(state) && "REAL".equals(connectionEnvironment);}
 public synchronized String generation(){return generation;}
 public synchronized void connection(String next){if(next.equals("RECONNECTING")||next.equals("RETRY_EXHAUSTED"))disconnects++;if(next.equals("STOPPED"))endedAt=clock.millis();String prior=state;state=next;version++;
  if(!next.equals("CONNECTED")){lastStatus=null;statusCodes=Map.of();ackChannels.clear();acknowledgements=0;}
  if(next.equals("CONNECTING")||next.equals("CONNECTED")&&!prior.equals("CONNECTING")){generation=UUID.randomUUID().toString();connectionEnvironment=config.environment;sequence=0;time=-1;cumulative=-1;bookTime=-1;lastBook=Map.of();previousTrade=null;ackChannels.clear();acknowledgements=0;minutes.clear();}
  if(next.equals("CONNECTED"))connections++;
 }
 public synchronized void acknowledged(String tr,String epoch){if(generation.equals(epoch)&&state.equals("CONNECTED")&&(Set.of("H0STCNT0","H0STASP0").contains(tr)||(config.gateA||restrictions!=null)&&"H0STMKO0".equals(tr))){ackChannels.add(tr);acknowledgements=ackChannels.size();version++;}}
 public synchronized void unacknowledged(String tr){if("H0STMKO0".equals(tr)){lastStatus=null;statusCodes=Map.of();}ackChannels.remove(tr);acknowledgements=ackChannels.size();version++;}
 public synchronized void subscriptionFailure(String tr){reasons.merge("SUBSCRIPTION_REJECTED_"+tr,1L,Long::sum);}
 public synchronized void rejected(){rejected++;}
 public synchronized Map<String,Object> status(){return Map.of("connection",state,"acknowledged",acknowledgements,"messages",accepted,"rejected",rejected,"generation",generation,"readOnly",true,"telemetry",telemetry(),"reasons",Map.copyOf(reasons),"version",version);}
 public synchronized List<KisBars.Bar> minuteBars(){return List.copyOf(minutes.values());}
 public synchronized boolean accept(KisFrameParser.Event e,long received){
  return accept(e,received,generation);
 }
 public synchronized void acceptFrame(List<KisFrameParser.Event> events,long received,String epoch){for(var event:events)accept(event,received,epoch);}
 private boolean reject(int channel,String reason){reasons.merge(reason,1L,Long::sum);return drop(channel,3);}
 public synchronized boolean accept(KisFrameParser.Event e,long received,String epoch){
  int channel=e.book()==null?0:1;
  if(!generation.equals(epoch))return reject(channel,"GENERATION");
  if(!config.enabled||!state.equals("CONNECTED"))return reject(channel,"DISCONNECTED");
  if(!config.environment.equals(connectionEnvironment))return reject(channel,"SOURCE");
  // One configured symbol, one short state/update/publication critical section. No provider I/O here.
  if(sequence>=9007199254740991L)return reject(channel,"SEQUENCE_EXHAUSTED");
  long seq=++sequence;
  if(!config.symbol.equals(e.code()))return drop(channel,0);
  if(e.timestamp()<=0||received<=0)return reject(channel,"INVALID_FIELD");
  if(e.timestamp()>received+2000)return drop(channel,1);
  if(received-e.timestamp()>20000)return drop(channel,2);
  if(e.book()!=null){
   Map<String,Object> levels;
   try{levels=immutableBook(e.book());}catch(RuntimeException ex){return reject(1,"INVALID_BOOK");}
   if(e.timestamp()<bookTime)return reject(1,"OLDER_TIME");
   if(e.timestamp()==bookTime&&levels.equals(lastBook)){duplicateBooks++;return reject(1,"DUPLICATE");}
   if(e.timestamp()==bookTime)sameSecondBooks++;
   bookTime=e.timestamp();lastBook=levels;book=new Snapshot(e.code(),"KIS",connectionEnvironment,generation,seq,e.timestamp(),received,0,0,"UNKNOWN",levels);version++;
   var b=new LinkedHashMap<String,Object>(levels);b.putAll(envelope(e,received,seq,"ORDERBOOK"));counts[1][4]++;
   if(!publish("/topic/kis/orderbook/"+e.code(),b,1))return false;
   accepted++;return true;
  }
  if(e.price()<=0||e.price()>9007199254740991L||e.volume()<0||e.volume()>9007199254740991L||e.tradeVolume()<0||e.tradeVolume()>e.volume())return reject(0,"INVALID_FIELD");
  if(e.timestamp()<time)return reject(0,"OLDER_TIME");
  boolean sameDay=time>0&&java.time.Instant.ofEpochMilli(time).atZone(KisBars.SEOUL).toLocalDate().equals(java.time.Instant.ofEpochMilli(e.timestamp()).atZone(KisBars.SEOUL).toLocalDate());
   if(e.marketState().equals("HALTED")){
    simulationGuard.hold("HALTED",Math.max(received,e.timestamp()));
    if(restrictions!=null)restrictions.veto(RestrictionJournal.HALT,epoch,received,Math.max(received,e.timestamp()));
   }
  if(trade!=null&&e.marketState().equals("HALTED")){trade=new Snapshot(trade.code(),trade.source(),trade.environment(),trade.generation(),trade.sequence(),trade.sourceTime(),trade.receivedAt(),trade.price(),trade.cumulativeVolume(),"HALTED",trade.levels());version++;}
  if(sameDay&&e.volume()<=cumulative)return reject(0,e.volume()<cumulative?"CUMULATIVE_DECREASE":e.equals(previousTrade)?"DUPLICATE":"CUMULATIVE_UNCERTAIN");
  long bucket=e.timestamp()/60000*60000;var old=minutes.get(bucket);
  // Only observed consecutive deltas belong to this minute. Gaps/reconnect/reset are unknown.
  // Never allocate unobserved cumulative gaps to a minute. Sum only accepted individual executions.
  if(sameDay&&e.volume()-cumulative!=e.tradeVolume())reasons.merge("CONTINUITY_UNKNOWN",1L,Long::sum);
  Long volume=old!=null&&old.volume()!=null?Math.addExact(old.volume(),e.tradeVolume()):e.tradeVolume();
  KisBars.Bar bar=new KisBars.Bar(bucket,old==null?e.price():old.open(),old==null?e.price():Math.max(old.high(),e.price()),old==null?e.price():Math.min(old.low(),e.price()),e.price(),volume,false);
  if(time>0&&time/60000!=bucket/60000)minuteBoundaries++;minuteUpdates++;counts[0][4]++;
  minutes.put(bucket,bar);while(minutes.size()>120)minutes.pollFirstEntry();time=e.timestamp();cumulative=e.volume();accepted++;
  trade=new Snapshot(e.code(),"KIS",connectionEnvironment,generation,seq,e.timestamp(),received,e.price(),e.volume(),e.marketState(),Map.of());previousTrade=e;version++;
  if(config.quoteContinuity && freshness(trade,received).equals("FRESH"))reference=trade;
  var q=new LinkedHashMap<String,Object>();q.put("code",e.code());q.put("source","KIS");q.put("price",e.price());q.put("sourceTime",e.timestamp());q.put("receivedAt",received);q.put("cumulativeVolume",e.volume());q.put("generation",generation);q.put("marketState",e.marketState().equals("HALTED")?"HALTED":KisBars.market(received));q.put("valid",true);q.put("readOnly",true);var minute=new LinkedHashMap<>(bar.json());minute.put("volumeProvenance","OBSERVED_PARTIAL");minute.put("lastSourceTime",e.timestamp());minute.put("lastVolume",e.volume());q.put("minute",minute);
  q.putAll(envelope(e,received,seq,"TRADE"));
  minute.put("feedGeneration",generation);
  return publish("/topic/kis/"+e.code(),q,0);
 }
 private Map<String,Object> envelope(KisFrameParser.Event e,long received,long seq,String channel){return Map.of("code",e.code(),"source","KIS","environment",connectionEnvironment,"market","KRX","channel",channel,"sourceTime",e.timestamp(),"receivedAt",received,"generation",generation,"sequence",seq,"stateVersion",version);}
 private static Map<String,Object> immutableBook(Map<String,Object> input){
  Map<String,Object> result=new LinkedHashMap<>();
  for(String side:List.of("askLevels","bidLevels")){
   if(!(input.get(side) instanceof List<?> levels)||levels.size()!=10)throw new IllegalArgumentException();
   List<Map<String,Long>> copy=new ArrayList<>();
   for(Object o:levels){if(!(o instanceof Map<?,?> level))throw new IllegalArgumentException();long p=Long.parseLong(level.get("price").toString()),q=Long.parseLong(level.get("quantity").toString());if(p<0||q<0||p>9007199254740991L||q>9007199254740991L)throw new IllegalArgumentException();copy.add(Map.of("price",p,"quantity",q));}
   long previous=side.equals("askLevels")?0:Long.MAX_VALUE;boolean empty=false;
   for(var level:copy){long p=level.get("price");if(p==0){empty=true;continue;}if(empty||(side.equals("askLevels")?p<previous:p>previous))throw new IllegalArgumentException();previous=p;}
   result.put(side,List.copyOf(copy));
  }return Map.copyOf(result);
 }
 private String freshness(Snapshot s,long now){if(s==null)return "NO_DATA";if(!s.generation().equals(generation))return "GENERATION";if(s.sourceTime()>now+2000||s.receivedAt()>now+2000||s.sourceTime()>s.receivedAt()+2000)return "FUTURE";return now-s.sourceTime()>20000||now-s.receivedAt()>20000?"STALE":"FRESH";}
 public synchronized State snapshot(){long now=clock.millis();return new State(config.symbol,connectionEnvironment,generation,version,state,Set.copyOf(ackChannels),trade,book,freshness(trade,now),freshness(book,now),"OBSERVED_PARTIAL",calendar.at(now));}
 public synchronized KrxMarketEvidence.Observation marketObservation() {
  if(previousTrade==null || trade==null || !generation.equals(trade.generation()) || !"CONNECTED".equals(state))return null;
  return KrxMarketEvidence.trade(trade,previousTrade.codes());
 }
 public synchronized KisPriceContract.Candidate candidate(String code,KisPriceContract.Side side){
  long now=clock.millis();var session=calendar.at(now);var reason=KisPriceContract.Reason.AVAILABLE;Long price=null, availableQuantity=null;
  if(!config.enabled)reason=KisPriceContract.Reason.OFF;
  else if(!config.symbol.equals(code))reason=KisPriceContract.Reason.SYMBOL;
  else if(!config.environment.equals(connectionEnvironment))reason=KisPriceContract.Reason.SOURCE;
  else if(!state.equals("CONNECTED"))reason=KisPriceContract.Reason.DISCONNECTED;
  else if(!ackChannels.containsAll(Set.of("H0STCNT0","H0STASP0")))reason=KisPriceContract.Reason.UNACKNOWLEDGED;
  else if(book==null||trade==null)reason=KisPriceContract.Reason.NO_DATA;
  else if(!freshness(book,now).equals("FRESH"))reason=KisPriceContract.Reason.valueOf(freshness(book,now));
  else if(!freshness(trade,now).equals("FRESH"))reason=KisPriceContract.Reason.valueOf(freshness(trade,now));
  else if(session==KrxSessionPolicy.Session.UNKNOWN_DAY)reason=KisPriceContract.Reason.UNKNOWN_DAY;
  else if(session!=KrxSessionPolicy.Session.CONTINUOUS)reason=KisPriceContract.Reason.MARKET_CLOSED;
  else if(trade.halt().equals("HALTED"))reason=KisPriceContract.Reason.HALTED;
  else if(!trade.halt().equals("OPEN"))reason=KisPriceContract.Reason.UNKNOWN_HALT;
  else if(side==null)reason=KisPriceContract.Reason.MISSING_SIDE;
  else {long ask=top("askLevels","price"),bid=top("bidLevels","price"),quantity=top(side==KisPriceContract.Side.BUY?"askLevels":"bidLevels","quantity");long p=side==KisPriceContract.Side.BUY?ask:bid;
   if(p<=0||quantity<=0)reason=KisPriceContract.Reason.MISSING_SIDE;
   else if(ask>0&&bid>0&&ask<=bid)reason=KisPriceContract.Reason.INVALID_BOOK;else {price=p; availableQuantity=quantity;}
  }
  return new KisPriceContract.Candidate(code,side,price,availableQuantity,"KIS",connectionEnvironment,"KRX",generation,version,book==null?null:book.sourceTime(),book==null?null:book.receivedAt(),price==null?null:Math.min(Math.min(book.sourceTime(),book.receivedAt()),Math.min(trade.sourceTime(),trade.receivedAt()))+20000,session,reason);
 }
 private long top(String side,String field){return ((Number)((Map<?,?>)((List<?>)book.levels().get(side)).get(0)).get(field)).longValue();}
 public synchronized KisPriceContract.Valuation valuation(String code){
  long now=clock.millis();
  Snapshot s=config.symbol.equals(code)?trade:null;
  String label=s==null?"UNAVAILABLE":!state.equals("CONNECTED")?"DISCONNECTED":
      !freshness(s,now).equals("FRESH")?freshness(s,now):calendar.at(now)==KrxSessionPolicy.Session.CLOSED?"CLOSED":"OBSERVED";
  if(config.quoteContinuity && config.symbol.equals(code)){
   var day=clock.instant().atZone(KisBars.SEOUL).toLocalDate();
   s=reference;
   if(s==null || !day.equals(java.time.Instant.ofEpochMilli(s.sourceTime()).atZone(KisBars.SEOUL).toLocalDate())
       || s.sourceTime()>now+2000 || s.receivedAt()>now+2000){s=null;label="UNAVAILABLE";}
   else if(calendar.at(now)==KrxSessionPolicy.Session.CLOSED)label="REFERENCE_AFTER_CLOSE";
   else if(!state.equals("CONNECTED") || !generation.equals(s.generation()))label="REFERENCE_DISCONNECTED";
   else if(!freshness(s,now).equals("FRESH") || calendar.at(now)!=KrxSessionPolicy.Session.CONTINUOUS)label="REFERENCE_LAST";
   else label="OBSERVED";
  }
  return new KisPriceContract.Valuation(code,s==null?null:s.price(),"KIS",s==null?connectionEnvironment:s.environment(),
      s==null?generation:s.generation(),s==null?null:s.sourceTime(),s==null?null:s.receivedAt(),label);
 }
}
