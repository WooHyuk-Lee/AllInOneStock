package com.lee.AllInOneStocks.service;
import com.lee.AllInOneStocks.kis.*;
import com.lee.AllInOneStocks.global.websocket.KisFrameParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
@Service
public class KisWebSocketService {
 @FunctionalInterface public interface Connector { CompletableFuture<WebSocketSession> open(TextWebSocketHandler handler,URI uri); }
 @org.springframework.beans.factory.annotation.Autowired private MarketSubscriptions market;
 private final Connector connector;
 private final KisAuthService auth;private final KisTransport transport;private final KisReadOnlyConfig config;private final KisFeed feed;private final ObjectMapper mapper;
 private final Set<String> desired=ConcurrentHashMap.newKeySet(),sent=new HashSet<>(),acks=new HashSet<>();
 private final ScheduledExecutorService executor=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"kis-readonly");t.setDaemon(true);return t;});
 private volatile WebSocketSession session;private volatile long lastMessage,nextAttempt,ticket,subscriptionAt;private volatile boolean stopped;private int failures,connections;private String approval;
 @org.springframework.beans.factory.annotation.Autowired
 public KisWebSocketService(KisAuthService a,KisTransport t,KisReadOnlyConfig c,KisFeed f,ObjectMapper m){this(a,t,c,f,m,standardConnector());}
 public KisWebSocketService(KisAuthService a,KisTransport t,KisReadOnlyConfig c,KisFeed f,ObjectMapper m,Connector x){auth=a;transport=t;config=c;feed=f;mapper=m;connector=x;}
 private static Connector standardConnector(){
  var client=new StandardWebSocketClient();
  client.getUserProperties().put("org.apache.tomcat.websocket.BLOCKING_SEND_TIMEOUT",750L);
  client.getUserProperties().put("org.apache.tomcat.websocket.SESSION_CLOSE_TIMEOUT",750L);
  return (handler,uri)->client.execute(handler,new WebSocketHttpHeaders(),uri);
 }
 @PostConstruct public void connect(){if(!stopped&&config.enabled&&config.websocket){if(!config.plaintext){feed.connection("PLAINTEXT_APPROVAL_REQUIRED");return;}config.configured();if(!config.multiSymbol)desired.add(config.symbol);executor.scheduleWithFixedDelay(this::tick,0,1,TimeUnit.SECONDS);}}
 public boolean isReadOnlySession(){return config.enabled;}
 public synchronized void subscribeToStock(String code){if(!stopped&&config.enabled&&code.equals(config.symbol))desired.add(code);}
 public synchronized void unsubscribe(String code){desired.remove(code);}
 public static long backoff(int n){return n>=8?300000:Math.min(60000,1000L<<Math.min(n,6));}
 private List<String> channels(){return config.gateA?List.of("H0STCNT0","H0STASP0","H0STMKO0"):List.of("H0STCNT0","H0STASP0");}
 private boolean controlledReconnect;
 private volatile long releaseTicket=-1;
 private final Set<String> attemptedSlots=new HashSet<>();
 private final Set<String> releasing=ConcurrentHashMap.newKeySet(),releaseAcks=ConcurrentHashMap.newKeySet();
 // A local operator writes the active generation only after separate approval. No HTTP trigger.
 private void checkReconnect() throws java.io.IOException {
  boolean financial=config.finalProfile==KisReadOnlyConfig.FinalProfile.FINAL_LIVE_A;
  if(connections!=1||session==null||!session.isOpen()||(financial?market.acknowledgedSlots()!=6:acks.size()!=3)||config.controlDir.isBlank())return;
  var file=java.nio.file.Path.of(config.controlDir).resolve("reconnect-generation");
  if(!java.nio.file.Files.isRegularFile(file,java.nio.file.LinkOption.NOFOLLOW_LINKS)||java.nio.file.Files.size(file)>64)return;
  if(!feed.generation().equals(java.nio.file.Files.readString(file).trim()))return;
  if(financial){
   for(var cmd:market.closeCommands())
    session.sendMessage(new TextMessage(mapper.writeValueAsString(subscription(approval,cmd.code(),"2",cmd.channel()))));
  }else for(String code:sent)send(code,"2");
  controlledReconnect=true;failed();
 }
 private volatile java.time.LocalDate streamDay;
 private void finishMarketSession() {
  if (session!=null && session.isOpen() && approval!=null) {
   for (var command:market.closeCommands()) {
    if (!attemptedSlots.contains(command.code()+"/"+command.channel()))continue;
    String outcome=bounded(()->{
     session.sendMessage(new TextMessage(mapper.writeValueAsString(subscription(approval,command.code(),"2",command.channel()))));
     return null;
    },750);
    if (!"RETURNED".equals(outcome))break;
    feed.unsubscribed();
   }
  }
  idleStream();
 }
 private void idleStream() {
  ticket++;
  var old=session; session=null;
  if(config.multiSymbol)market.reset("");
  feed.connection("DISCONNECTED");
  sent.clear();acks.clear();attemptedSlots.clear();approval=null;
  try{if(old!=null)old.close();}catch(Exception ignored){}
 }
 private synchronized void failed(){if(stopped)return;
  if(config.continuousPaper){
   idleStream();auth.invalidateApprovalKey();failures=Math.min(8,failures+1);
   nextAttempt=System.currentTimeMillis()+backoff(failures);
   return;
  }
  if(!transport.reconnectAllowed() || connections>=config.multiMaxConnections || failures>=2
     || config.finalProfile==KisReadOnlyConfig.FinalProfile.FINAL_LIVE_A && !controlledReconnect)transport.endGateB();ticket++;if(config.multiSymbol)market.reset("");feed.connection(config.gateA||connections>=3||failures>=2?"RETRY_EXHAUSTED":"RECONNECTING");nextAttempt=System.currentTimeMillis()+backoff(++failures)+ThreadLocalRandom.current().nextLong(500);var old=session;session=null;sent.clear();acks.clear();try{if(old!=null)old.close();}catch(Exception ignored){}}
 synchronized void tick(){
  if(stopped)return;
  if(config.continuousPaper){
   var today=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
   if(!today.equals(streamDay)){
    finishMarketSession();auth.invalidateApprovalKey();connections=0;failures=0;nextAttempt=0;streamDay=today;
   }
   if(!transport.streamActive() || transport.authBlocked()){
    if(session!=null)finishMarketSession();
    return;
   }
  }else if(!transport.active()||transport.authBlocked()){close();return;}
  if(feed.status().get("connection").toString().startsWith("PUBLICATION_")){failed();return;}
  try{
   if(config.gateA){config.checkGateDay(java.time.Clock.systemUTC());if(!config.gateB)checkReconnect();}
   if(config.finalProfile==KisReadOnlyConfig.FinalProfile.FINAL_LIVE_A)checkReconnect();
   if(session==null||!session.isOpen()){
    if(config.multiSymbol&&!market.hasConsumers())return;
    if((config.gateA || config.finalProfile==KisReadOnlyConfig.FinalProfile.FINAL_LIVE_A) && connections>0&&!controlledReconnect){
     if(session!=null)failed();
     return;
    }
    if(!config.continuousPaper && (connections>=(config.multiSymbol?config.multiMaxConnections:3)||failures>=3)
            || System.currentTimeMillis()<nextAttempt)return;
    controlledReconnect=false;connections++;approval=auth.getApprovalKey();feed.attempt();long id=++ticket;feed.connection("CONNECTING");
    if(config.multiSymbol)market.reset(feed.generation());
    transport.spend("CONNECT");
    var future=connector.open(handler(id),URI.create(config.socket()));
    try{session=future.get(10,TimeUnit.SECONDS);}catch(Exception e){future.cancel(true);throw e;}
    lastMessage=System.currentTimeMillis();sent.clear();acks.clear();attemptedSlots.clear();feed.connection("CONNECTED");
   }
   if(System.currentTimeMillis()-lastMessage>60000||!sent.isEmpty()&&acks.size()<channels().size()&&System.currentTimeMillis()-subscriptionAt>10000){failed();return;}
   if(config.multiSymbol){
    if(config.quoteContinuity && market.ackExpired(System.currentTimeMillis())){failed();return;}
    if(config.continuousPaper && market.acknowledgedSlots()==6)failures=0;
    for(var command:market.commands(System.currentTimeMillis())){
      if(command.type().equals("1")){
       transport.spend("REGISTER");
       if(config.quoteContinuity)attemptedSlots.add(command.code()+"/"+command.channel());
      }
      session.sendMessage(new TextMessage(mapper.writeValueAsString(subscription(approval,command.code(),command.type(),command.channel()))));
    }
    if(market.releasedAndIdle()){
     var old=session;ticket++;session=null;market.reset("");feed.connection("DISCONNECTED");
     old.close();
    }
    return;
   }
   for(String code:new HashSet<>(sent))if(!desired.contains(code)){send(code,"2");sent.remove(code);}
   for(String code:desired)if(!sent.contains(code)){send(code,"1");sent.add(code);subscriptionAt=System.currentTimeMillis();}
  }catch(Exception e){failed();}
 }
 public TextWebSocketHandler handler(long id){String epoch=feed.generation();return new TextWebSocketHandler(){
  private boolean current(){return !stopped&&ticket==id&&(!config.gateA||transport.active()&&!transport.authBlocked())
          && (!config.continuousPaper || java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).equals(streamDay)
              && transport.streamActive()&&!transport.authBlocked());}
  @Override public void afterConnectionEstablished(WebSocketSession s)throws Exception{if(!current())s.close();else s.setTextMessageSizeLimit(65536);}
  @Override public void handleTextMessage(WebSocketSession s,TextMessage msg){
   if(stopped){
    if(config.quoteContinuity && releaseTicket==id && msg.getPayload().startsWith("{"))try{
     var n=mapper.readTree(msg.getPayload());var h=n.path("header");var b=n.path("body");
     var key=h.path("tr_key").asText()+"/"+h.path("tr_id").asText();
     if(releasing.contains(key) && "0".equals(b.path("rt_cd").asText()) && "UNSUBSCRIBE SUCCESS".equals(b.path("msg1").asText().trim()))releaseAcks.add(key);
    }catch(Exception ignored){}
    return;
   }
   synchronized(KisWebSocketService.this){if(!current())return;long received=System.currentTimeMillis();lastMessage=received;
   String channel="UNKNOWN";
   try{String raw=msg.getPayload();if(raw.startsWith("{")){
    var n=mapper.readTree(raw);String tr=n.path("header").path("tr_id").asText();
    if(tr.equals("PINGPONG")){byte[] bytes=raw.getBytes(StandardCharsets.UTF_8);if(bytes.length<=125){s.sendMessage(new PongMessage(ByteBuffer.wrap(bytes)));feed.heartbeat();}else throw new IllegalArgumentException();return;}
    if(config.multiSymbol){
     if("0".equals(n.path("body").path("rt_cd").asText()) && "UNSUBSCRIBE SUCCESS".equals(n.path("body").path("msg1").asText().trim())){
      market.releaseAck(epoch,n.path("header").path("tr_key").asText(),tr);return;
     }
     if(config.quoteContinuity && !"SUBSCRIBE SUCCESS".equals(n.path("body").path("msg1").asText().trim()))
      throw new KisTransport.Failure("SUBSCRIPTION_CONTRACT");
     market.ack(epoch,n.path("header").path("tr_key").asText(),tr,
       "0".equals(n.path("body").path("rt_cd").asText()),n.path("body").path("msg_cd").asText());
     return;
    }
    if(!channels().contains(tr)||!config.symbol.equals(n.path("header").path("tr_key").asText()))throw new IllegalArgumentException();
    if(!n.path("body").path("rt_cd").asText().equals("0")){feed.subscriptionFailure(tr);feed.connection("SUBSCRIPTION_REJECTED");close();return;}
    synchronized(KisWebSocketService.this){if(current()&&desired.contains(config.symbol)&&sent.contains(config.symbol)&&acks.add(tr))feed.acknowledged(tr,epoch);}return;
   }
   String[] envelope=raw.split("\\|",4);channel=envelope.length>1?envelope[1]:"UNKNOWN";int declared=0;
   try{if(envelope.length>2)declared=Integer.parseInt(envelope[2]);}catch(NumberFormatException ignored){}
   if(config.multiSymbol){
    if(config.quoteContinuity && MarketSubscriptions.STATUS.equals(channel)){
     for(var event:new KisFrameParser().parseStatus(raw))market.status(epoch,event,received);
     return;
    }
    for(var e:new KisFrameParser().parse(raw,received))market.accept(epoch,channel,e,received);
    return;
   }
   feed.frame(channel,declared);
   if("H0STMKO0".equals(channel)){
    if(!config.gateA||!desired.contains(config.symbol)){feed.processingRejected(channel);return;}
    var records=new KisFrameParser().parseStatus(raw);feed.parsed(channel,records.size());
    feed.statusEvents(records,received,epoch);return;
   }
   var events=new KisFrameParser().parse(raw,received);feed.parsed(channel,events.size());
   if(current()&&desired.contains(config.symbol))feed.acceptFrame(events,received,epoch);else feed.processingRejected(channel);
   }catch(KisTransport.Failure rejected){if(config.quoteContinuity&&MarketSubscriptions.STATUS.equals(channel))market.invalidStatus(epoch,received);failed();}
    catch(Exception e){feed.parseRejected(channel);if(config.quoteContinuity&&MarketSubscriptions.STATUS.equals(channel)){market.invalidStatus(epoch,received);failed();}}}
  }
  @Override public void handleTransportError(WebSocketSession s,Throwable t){if(stopped)return;synchronized(KisWebSocketService.this){if(current())failed();}}
  @Override public void afterConnectionClosed(WebSocketSession s,CloseStatus status){if(stopped)return;synchronized(KisWebSocketService.this){if(current())failed();}}
 };}
 public static Map<String,Object> subscription(String approval,String code,String type,String tr){
  if(!Set.of("1","2").contains(type)||!(Set.of("H0STCNT0","H0STASP0").contains(tr)||"H0STMKO0".equals(tr)&&Set.of("005930","000660").contains(code))||!code.matches("[0-9]{6}"))throw new IllegalArgumentException("Read-only subscription boundary");
  return Map.of("header",Map.of("approval_key",approval,"custtype","P","tr_type",type,"content-type","utf-8"),"body",Map.of("input",Map.of("tr_id",tr,"tr_key",code)));
 }
 private void send(String code,String type)throws java.io.IOException{for(String tr:channels()){if(type.equals("2")){acks.remove(tr);feed.unacknowledged(tr);}session.sendMessage(new TextMessage(mapper.writeValueAsString(subscription(approval,code,type,tr))));if(type.equals("2"))feed.unsubscribed();}}
 // Cleanup uses only the captured socket and its existing approval. A timed-out write
 // must not be followed by another write to that socket; closing it is still required.
 private static String bounded(java.util.concurrent.Callable<Void> action,long timeoutMs) {
  var task=new FutureTask<>(action);
  var worker=new Thread(task,"kis-ws-cleanup");
  worker.setDaemon(true);
  worker.start();
  try {task.get(timeoutMs,TimeUnit.MILLISECONDS);return "RETURNED";}
  catch(TimeoutException ex){task.cancel(true);return "TIMEOUT";}
  catch(InterruptedException ex){task.cancel(true);Thread.currentThread().interrupt();return "INTERRUPTED";}
  catch(ExecutionException ex){return "FAILED";}
 }
 @PreDestroy public synchronized void close(){
  if(stopped)return;
  releaseTicket=ticket;stopped=true;
  int confirmed=config.multiSymbol?market.acknowledgedSlots():acks.size();
  var multiReleases=config.multiSymbol?market.closeCommands():List.<MarketSubscriptions.Command>of();
  transport.stopSession();
  if(config.multiSymbol)market.reset("");
  ticket++;
  var socket=session;
  var credential=approval;
  var symbols=Set.copyOf(sent);
  feed.connection("STOPPING");
  session=null;
  approval=null;
  sent.clear();desired.clear();acks.clear();
  var outcomes=new LinkedHashMap<String,String>();
  int attempts=0,completed=0,failed=0,timedOut=0;
  String socketResult="ALREADY_CLOSED";
  boolean writable=socket!=null && socket.isOpen();
  try {
   var targets=new ArrayList<>(multiReleases);
   for(String symbol:symbols)for(String channel:channels())targets.add(new MarketSubscriptions.Command(symbol,channel,"2"));
   for(var target:targets){
    String symbol=target.code(),channel=target.channel();
    if(config.quoteContinuity && !attemptedSlots.contains(symbol+"/"+channel))continue;
    String result="NOT_SENT";
    if(writable){
     attempts++;
     if(config.quoteContinuity)releasing.add(symbol+"/"+channel);
     result=bounded(()->{
      var payload=subscription(credential,symbol,"2",channel);
      socket.sendMessage(new TextMessage(mapper.writeValueAsString(payload)));
      return null;
     },1000);
     if(result.equals("RETURNED")){completed++;feed.unsubscribed();}
     else if(result.equals("FAILED")){failed++;}
     else {timedOut++;writable=false;}
    }
    outcomes.put(config.multiSymbol?symbol+"/"+channel:channel,result);
   }
  } finally {
   if(config.quoteContinuity && completed>0){
    long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(1000);
    while(releaseAcks.size()<completed && System.nanoTime()<deadline)try{wait(25);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();break;}
   }
   if(socket!=null && socket.isOpen())
    socketResult=bounded(()->{socket.close();return null;},1250);
   executor.shutdown();
   feed.recordShutdown(Map.of("targets",outcomes.size(),"subscriptionAcks",confirmed,
     "attempts",attempts,"clientReturns",completed,"sendFailures",failed,"incomplete",timedOut,
     "channels",Map.copyOf(outcomes),"providerAck",!releaseAcks.isEmpty()&&releaseAcks.size()==outcomes.size()?"VERIFIED":releaseAcks.isEmpty()?"UNVERIFIED":"PARTIAL",
     "providerAckChannels",Set.copyOf(releaseAcks),"socketClose",socketResult));
   feed.connection("STOPPED");
  }
 }
}
