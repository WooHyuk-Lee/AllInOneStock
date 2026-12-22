package com.lee.AllInOneStocks.kis;
import com.fasterxml.jackson.databind.*;
import org.springframework.stereotype.Component;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
/** Explicit read-only operation boundary; no account, order or arbitrary URL operation. */
@Component
public class KisTransport {
 public enum Operation {
  TOKEN("POST","/oauth2/tokenP",""),APPROVAL("POST","/oauth2/Approval",""),
  PRICE("GET","/uapi/domestic-stock/v1/quotations/inquire-price","FHKST01010100"),
  BOOK("GET","/uapi/domestic-stock/v1/quotations/inquire-asking-price-exp-ccn","FHKST01010200"),
  INDEX("GET","/uapi/domestic-stock/v1/quotations/inquire-index-price","FHPUP02100000"),
  SECTORS("GET","/uapi/domestic-stock/v1/quotations/inquire-index-category-price","FHPUP02140000"),
  HOLIDAY("GET","/uapi/domestic-stock/v1/quotations/chk-holiday","CTCA0903R"),
  VI_HISTORY("GET","/uapi/domestic-stock/v1/quotations/inquire-vi-status","FHPST01390000"),
  DAILY("GET","/uapi/domestic-stock/v1/quotations/inquire-daily-itemchartprice","FHKST03010100"),
  MINUTE("GET","/uapi/domestic-stock/v1/quotations/inquire-time-itemchartprice","FHKST03010200");
  public final String method,path,tr;Operation(String m,String p,String t){method=m;path=p;tr=t;}
 }
 public static class Failure extends RuntimeException {public Failure(String code){super(code);}}
 public record Reply(int status,byte[] body,String continuation){
  public Reply(int status,byte[] body){this(status,body,"");}
 }
 private final Map<Operation,Integer> attempts=new EnumMap<>(Operation.class);
 private final Map<Operation,Integer> http=new EnumMap<>(Operation.class);
 private final Map<Operation,String> pages=new EnumMap<>(Operation.class);
 private final Map<Operation,String> results=new EnumMap<>(Operation.class);
 public synchronized Map<String,Object> diagnostics(){return Map.of("attempts",Map.copyOf(attempts),"http",Map.copyOf(http),"outcome",Map.copyOf(results),"continuation",Map.copyOf(pages));}
 synchronized void validation(Operation op,String outcome){results.put(op,outcome);}
 static Map<String,String> statusQuery(Operation op,String day){
  return switch(op){
   case HOLIDAY -> Map.of("BASS_DT",day,"CTX_AREA_FK","","CTX_AREA_NK","");
   case VI_HISTORY -> Map.of("FID_DIV_CLS_CODE","0","FID_COND_SCR_DIV_CODE","20139","FID_MRKT_CLS_CODE","K",
     "FID_INPUT_ISCD","005930","FID_RANK_SORT_CLS_CODE","0","FID_INPUT_DATE_1",day,"FID_TRGT_CLS_CODE","","FID_TRGT_EXLS_CLS_CODE","");
   default -> throw new Failure("QUERY_BOUNDARY");
  };
 }
 private boolean sessionReserved;
 private void reserve(String marker,String failure){
  if(config.controlDir.isBlank())throw new Failure("DAILY_LEDGER_REQUIRED");
  try{java.nio.file.Files.createFile(java.nio.file.Path.of(config.controlDir).resolve(marker));}
  catch(java.io.IOException e){throw new Failure(failure);}
 }
 @FunctionalInterface public interface Wire {Reply exchange(URI uri,String method,Map<String,String> headers,byte[] body)throws Exception;}
 private final KisReadOnlyConfig config;private final ObjectMapper mapper;private final Wire wire;private final Clock clock;
 private final long started;private long blockedUntil;private Long lastCompletionNanos;private int rest,tokens,approvals,informationAttempts;private volatile boolean authFailed;
 @org.springframework.beans.factory.annotation.Autowired
 public KisTransport(KisReadOnlyConfig c,ObjectMapper m,PaperGateB gate){this(c,m,new KisHttpsWire(),Clock.systemUTC());this.gate=gate;}
 private PaperGateB gate;
 private final Set<String> rehearsalSnapshots=new HashSet<>();
 KisTransport(KisReadOnlyConfig c,ObjectMapper m,Wire w,Clock clock,PaperGateB g){this(c,m,w,clock);gate=g;}
 private volatile boolean stopped;
 public void stopSession(){stopped=true;endGateB();}
 public void endGateB(){if((config.gateB || config.multiExecution) && gate!=null)gate.end();}
 public boolean reconnectAllowed(){return config.dayOperation && gate!=null && gate.active() && !authFailed;}
 public void spend(String kind){if(config.quoteContinuity){if(gate==null)throw new Failure("DAY_BUDGET_UNVERIFIED");gate.reserve(kind);}}
 public String operationDenial(){return gate==null?null:gate.stopReason();}
 public KisTransport(KisReadOnlyConfig c,ObjectMapper m,Wire w,Clock k){config=c;mapper=m;wire=w;clock=k;started=k.millis();}
 public synchronized void authenticationFailed(){authFailed=true;endGateB();}
 public synchronized boolean authBlocked(){return authFailed;}
 public boolean streamActive(){return active() && (!config.continuousPaper || gate!=null && gate.streamActive());}
 public KrxSessionPolicy.Session reviewedSession(){return gate==null?KrxSessionPolicy.Session.UNKNOWN_DAY:gate.reviewedSession();}
 public boolean displayActive(){
  long elapsed=clock.millis()-started;
  return config.enabled && config.multiSymbol && !config.gateA && !config.gateB && (!config.multiExecution || gate!=null && gate.active()) && !stopped && !authFailed
      && (config.continuousPaper || elapsed>=0 && elapsed<config.seconds*1000L);
 }
 public synchronized boolean active(){
  long elapsed=clock.millis()-started;
  return !stopped && config.enabled && (!(config.gateB || config.multiExecution) || gate!=null && gate.active())
      && (config.continuousPaper || elapsed>=0 && elapsed<config.seconds*1000L);
 }
 public synchronized Map<String,Object> status(){
  boolean available=active();
  int cap=config.continuousPaper?(gate==null?0:gate.serviceRestLimit()):config.gateA?Math.min(config.budget,4):config.budget;
  return Map.of("enabled",config.enabled,"active",available,"environment",config.environment,"restAttempts",rest,
          "tokenAttempts",tokens,"approvalAttempts",approvals,"orderAttempts",0,"restBudget",cap,"authBlocked",authFailed,
          "budgetScope",config.continuousPaper?"REVIEWED_KST_DAY":"SESSION");
 }
 public static void boundary(String host,String method,String path,String tr){
  if(!Set.of("https://openapi.koreainvestment.com:9443","https://openapivts.koreainvestment.com:29443").contains(host)||(!host.equals("https://openapi.koreainvestment.com:9443")&&(tr.equals(Operation.HOLIDAY.tr)||tr.equals(Operation.VI_HISTORY.tr)||tr.equals(Operation.INDEX.tr)||tr.equals(Operation.SECTORS.tr)))||Arrays.stream(Operation.values()).noneMatch(o->o.method.equals(method)&&o.path.equals(path)&&o.tr.equals(tr)))throw new Failure("READ_ONLY_BOUNDARY");
 }
 public synchronized JsonNode call(Operation op,Map<String,String> query,Map<String,String> body,String token){
  config.configured();if(!active())throw new Failure("SESSION_ENDED");if(authFailed)throw new Failure("AUTH_BLOCKED");
  String host=config.host();boundary(host,op.method,op.path,op.tr);long now=clock.millis();if(now<blockedUntil)throw new Failure("BACKOFF");
  boolean history=op==Operation.DAILY || op==Operation.MINUTE;
  if(config.continuousPaper && !history && op!=Operation.TOKEN && !streamActive())throw new Failure("OUTSIDE_CONTINUOUS_SESSION");
  if((config.gateB || config.multiExecution) && !Set.of(Operation.TOKEN,Operation.APPROVAL,Operation.PRICE,Operation.BOOK).contains(op)
      && !(config.continuousPaper && history))throw new Failure("GATE_B_BUDGET_ZERO");
  boolean info=op==Operation.INDEX || op==Operation.SECTORS;
  if (info && (!config.multiSymbol || config.informationBudget==0 || config.gateA || config.gateB || config.multiExecution))throw new Failure("INFORMATION_OFF");
  boolean statusOp=op==Operation.HOLIDAY||op==Operation.VI_HISTORY;
  if(config.gateA)config.checkGateDay(clock);
  if(statusOp&&!config.gateA)throw new Failure("GATE_DISABLED");
  if(config.gateA&&(op==Operation.DAILY||op==Operation.MINUTE))throw new Failure("HISTORY_BUDGET_ZERO");
  if(op.method.equals("GET")){
   if (info) {
    boolean allowed=op==Operation.SECTORS ? query.equals(MarketInformation.SECTOR_QUERY)
      : MarketInformation.INDICES.containsKey(query.getOrDefault("FID_INPUT_ISCD","")) && query.size()==2 && "U".equals(query.get("FID_COND_MRKT_DIV_CODE"));
    if (!allowed || !body.isEmpty()) throw new Failure("QUERY_BOUNDARY");
    if (informationAttempts>=config.informationBudget) throw new Failure("INFORMATION_BUDGET");
   } else if(statusOp){
    if(!query.equals(statusQuery(op,config.gateDate.replace("-","")))||!body.isEmpty())throw new Failure("QUERY_BOUNDARY");
   }else{
   if(!config.permitsQuote(query.get("FID_INPUT_ISCD"))||!"J".equals(query.get("FID_COND_MRKT_DIV_CODE")))throw new Failure("SYMBOL_BOUNDARY");
   Set<String> allowed=new HashSet<>(List.of("FID_INPUT_ISCD","FID_COND_MRKT_DIV_CODE"));
   if(op==Operation.DAILY)allowed.addAll(List.of("FID_INPUT_DATE_1","FID_INPUT_DATE_2","FID_PERIOD_DIV_CODE","FID_ORG_ADJ_PRC"));
   if(op==Operation.MINUTE)allowed.addAll(List.of("FID_INPUT_HOUR_1","FID_PW_DATA_INCU_YN","FID_ETC_CLS_CODE"));
   if(!allowed.equals(query.keySet())||!body.isEmpty())throw new Failure("QUERY_BOUNDARY");
   if(op==Operation.DAILY&&(!"D".equals(query.get("FID_PERIOD_DIV_CODE"))||!"0".equals(query.get("FID_ORG_ADJ_PRC"))))throw new Failure("ADJUSTMENT_BOUNDARY");
   }
   if(config.gateA&&attempts.containsKey(op))throw new Failure("OPERATION_BUDGET");
   if(!config.continuousPaper && (rest>=config.budget || !info && rest-informationAttempts>=config.budget-config.informationBudget)){
    if(config.dayOperation && gate!=null)gate.budgetBlocked();
    throw new Failure("REST_BUDGET");
   }
   if(token==null||token.isBlank())throw new Failure("TOKEN_REQUIRED");
  }else{
   Set<String> expected=Set.of("grant_type","appkey",op==Operation.TOKEN?"appsecret":"secretkey");
   if(!query.isEmpty()||!body.keySet().equals(expected)||!"client_credentials".equals(body.get("grant_type"))||!config.key.equals(body.get("appkey"))||!config.secret.equals(body.get(op==Operation.TOKEN?"appsecret":"secretkey")))throw new Failure("AUTH_BODY_BOUNDARY");
  }
  // Serialized at one request/second; provider rejects parallel loads. No automatic retry.
  long minimum=java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(config.quoteContinuity?gate.spacing():1000);
  long delay=lastCompletionNanos==null?0:minimum-(System.nanoTime()-lastCompletionNanos);
  if(delay>0)try{java.util.concurrent.TimeUnit.NANOSECONDS.sleep(delay);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new Failure("INTERRUPTED");}
  if(!active())throw new Failure("SESSION_ENDED");
  if(config.gateA)config.checkGateDay(clock);
  if(config.gateA&&!sessionReserved){
   if(!config.gateSessionId.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"))throw new Failure("SESSION_LEDGER_REQUIRED");
   reserve("session-"+config.gateSessionId+".used","SESSION_LEDGER_BLOCKED");sessionReserved=true;
  }
  if(op==Operation.HOLIDAY)reserve("040-"+config.gateDate+".used","DAILY_LEDGER_BLOCKED");
  if(config.multiExecution && (!config.dayOperation || config.finalProfile!=KisReadOnlyConfig.FinalProfile.NONE)
          && op.method.equals("GET") && !rehearsalSnapshots.add(op.name()+":"+query.get("FID_INPUT_ISCD")))
   throw new Failure("OPERATION_BUDGET");
  if(op==Operation.TOKEN && !config.dayOperation && tokens>=1)throw new Failure("TOKEN_BUDGET");
  if(op==Operation.APPROVAL && !config.dayOperation && approvals>=1)throw new Failure("APPROVAL_BUDGET");
  var reservationDay=LocalDate.now(clock.withZone(KisBars.SEOUL));

  spend(op==Operation.TOKEN?"TOKEN":op==Operation.APPROVAL?"APPROVAL":"REST");
  if(config.continuousPaper && (!reservationDay.equals(LocalDate.now(clock.withZone(KisBars.SEOUL)))
          || !active() || !history && op!=Operation.TOKEN && !streamActive()))throw new Failure("SESSION_CHANGED");
  if(op==Operation.TOKEN)tokens++;else if(op==Operation.APPROVAL)approvals++;else rest++;
  if(info)informationAttempts++;
  attempts.merge(op,1,Integer::sum);
  try{
   String qs=query.entrySet().stream().sorted(Map.Entry.comparingByKey()).map(e->URLEncoder.encode(e.getKey(),StandardCharsets.UTF_8)+"="+URLEncoder.encode(e.getValue(),StandardCharsets.UTF_8)).collect(java.util.stream.Collectors.joining("&"));
   Map<String,String> h=new HashMap<>(Map.of("Content-Type","application/json; charset=utf-8","Accept","application/json"));
   if(op.method.equals("GET")){h.put("authorization","Bearer "+token);h.put("appkey",config.key);h.put("appsecret",config.secret);h.put("tr_id",op.tr);h.put("custtype","P");}
   Reply reply=wire.exchange(URI.create(host+op.path+(qs.isEmpty()?"":"?"+qs)),op.method,h,mapper.writeValueAsBytes(body));
   http.put(op,reply.status);
   if(reply.status==401||reply.status==403){authFailed=true;throw new Failure("AUTH_FAILED");}
   if(reply.status!=200){blockedUntil=clock.millis()+60000;throw new Failure(reply.status==429?"RATE_LIMITED":"HTTP_ERROR");}
   if(reply.body.length>1048576)throw new Failure("RESPONSE_TOO_LARGE");JsonNode data=mapper.readTree(reply.body);
   if(data==null||!data.isObject())throw new Failure("INVALID_JSON");
   if(op.method.equals("GET")&&!"0".equals(data.path("rt_cd").asText())){blockedUntil=clock.millis()+60000;String code=data.path("msg_cd").asText();if(code.startsWith("EGW0012"))authFailed=true;throw new Failure(code.equals("EGW00201")?"RATE_LIMITED":"BUSINESS_ERROR");}
   if(statusOp){
    if(!"0".equals(data.path("rt_cd").textValue()))throw new Failure("BUSINESS_ERROR");
    String more=reply.continuation==null?"":reply.continuation.trim();
    pages.put(op,more.isEmpty()?"ABSENT_OR_BLANK":Set.of("D","E","M","F").contains(more)?more:"OTHER");
    if(!Set.of("","D","E").contains(more))throw new Failure("INCOMPLETE_PAGE");
   }
   results.put(op,"OK");return data;
  }catch(com.fasterxml.jackson.core.JsonProcessingException invalid){
   endGateB();results.put(op,"INVALID_JSON");blockedUntil=clock.millis()+60000;throw new Failure("INVALID_JSON");
  }catch(Failure e){
   if (!config.continuousPaper || authFailed || !"RATE_LIMITED".equals(e.getMessage()) && !"HTTP_ERROR".equals(e.getMessage())
           && !Set.of("TRANSPORT_OUTCOME_UNKNOWN","CONNECT_TIMEOUT","READ_TIMEOUT","BODY_DEADLINE","REQUEST_DEADLINE").contains(e.getMessage())) endGateB();
   if(Set.of("TRANSPORT_OUTCOME_UNKNOWN","CONNECT_TIMEOUT","READ_TIMEOUT","BODY_DEADLINE","REQUEST_DEADLINE").contains(e.getMessage()))blockedUntil=clock.millis()+60000;
   results.put(op,e.getMessage());throw e;}catch(Exception e){endGateB();results.put(op,"TRANSPORT_OR_JSON_ERROR");blockedUntil=clock.millis()+60000;throw new Failure("TRANSPORT_OR_JSON_ERROR");}
  finally{lastCompletionNanos=System.nanoTime();}
 }
 @jakarta.annotation.PreDestroy
 public void close(){if(wire instanceof KisHttpsWire production)production.close();}
}
