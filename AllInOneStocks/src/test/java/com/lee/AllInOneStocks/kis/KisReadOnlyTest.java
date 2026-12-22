package com.lee.AllInOneStocks.kis;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.lee.AllInOneStocks.service.*;
import com.lee.AllInOneStocks.global.websocket.KisFrameParser;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
class KisReadOnlyTest {
 ObjectMapper mapper=new ObjectMapper();KisReadOnlyConfig c;MutableClock clock;
 static class MutableClock extends Clock {long now=Instant.parse("2026-11-25T01:00:00Z").toEpochMilli();public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId z){return this;}public Instant instant(){return Instant.ofEpochMilli(now);}}
 @BeforeEach void setup(){c=new KisReadOnlyConfig();c.enabled=true;c.key="synthetic-key";c.secret="synthetic-secret";clock=new MutableClock();}
 Map<String,String> query(){return Map.of("FID_INPUT_ISCD","005930","FID_COND_MRKT_DIV_CODE","J");}
 KisTransport transport(String json,int status){return new KisTransport(c,mapper,(u,m,h,b)->{clock.now+=1001;return new KisTransport.Reply(status,json.getBytes());},clock);}
 @Test void offHasZeroOutbound(){c.enabled=false;var wire=mock(KisTransport.Wire.class);var t=new KisTransport(c,mapper,wire,clock);assertThatThrownBy(()->t.call(KisTransport.Operation.PRICE,query(),Map.of(),"fake")).hasMessage("NOT_CONFIGURED");verifyNoInteractions(wire);}
 @ParameterizedTest @ValueSource(strings={"/uapi/domestic-stock/v1/trading/order-cash","/uapi/domestic-stock/v1/trading/order-rvsecncl","/uapi/domestic-stock/v1/trading/inquire-balance","/uapi/domestic-stock/v1/trading/inquire-daily-ccld","/oauth2/tokenP/../trading","/oauth2/tokenP?account=x"})
 void allNonallowlistedRoutesBlocked(String path){assertThatThrownBy(()->KisTransport.boundary(c.host(),"POST",path,"")).hasMessage("READ_ONLY_BOUNDARY");assertThatThrownBy(()->KisTransport.boundary(c.host(),"GET",path,"FHKST01010100")).hasMessage("READ_ONLY_BOUNDARY");}
 @Test void methodHostAndTrMustMatch(){for(String host:List.of("http://openapi.koreainvestment.com:9443","https://example.com","https://openapi.koreainvestment.com:9443@evil.com"))assertThatThrownBy(()->KisTransport.boundary(host,"GET",KisTransport.Operation.PRICE.path,KisTransport.Operation.PRICE.tr)).hasMessage("READ_ONLY_BOUNDARY");assertThatThrownBy(()->KisTransport.boundary(c.host(),"GET",KisTransport.Operation.PRICE.path,"TTTC0802U")).hasMessage("READ_ONLY_BOUNDARY");}
 @Test void symbolAndExtraQueryBlocked(){var t=transport("{\"rt_cd\":\"0\"}",200);assertThatThrownBy(()->t.call(KisTransport.Operation.PRICE,Map.of("FID_INPUT_ISCD","000660","FID_COND_MRKT_DIV_CODE","J"),Map.of(),"fake")).hasMessage("SYMBOL_BOUNDARY");var q=new HashMap<>(query());q.put("CANO","synthetic");assertThatThrownBy(()->t.call(KisTransport.Operation.PRICE,q,Map.of(),"fake")).hasMessage("QUERY_BOUNDARY");assertThat(t.status().get("restAttempts")).isEqualTo(0);}
 @ParameterizedTest @ValueSource(ints={401,403}) void authFailureNoRetry(int status){var t=transport("{}",status);assertThatThrownBy(()->t.call(KisTransport.Operation.PRICE,query(),Map.of(),"fake")).hasMessage("AUTH_FAILED");assertThatThrownBy(()->t.call(KisTransport.Operation.PRICE,query(),Map.of(),"fake")).hasMessage("AUTH_BLOCKED");assertThat(t.status().get("restAttempts")).isEqualTo(1);}
 @ParameterizedTest @ValueSource(ints={429,500,502}) void httpBackoff(int status){var t=transport("{}",status);assertThatThrownBy(()->t.call(KisTransport.Operation.PRICE,query(),Map.of(),"fake")).isInstanceOf(KisTransport.Failure.class);assertThatThrownBy(()->t.call(KisTransport.Operation.PRICE,query(),Map.of(),"fake")).hasMessage("BACKOFF");}
 @ParameterizedTest @ValueSource(strings={"{","[]","{\"rt_cd\":\"1\",\"msg_cd\":\"EGW00201\"}","{\"rt_cd\":\"1\",\"msg_cd\":\"OTHER\"}"}) void malformedOrBusinessFailure(String body){var t=transport(body,200);assertThatThrownBy(()->t.call(KisTransport.Operation.PRICE,query(),Map.of(),"fake")).isInstanceOf(KisTransport.Failure.class);}
 @Test void timeoutIsSanitized(){var t=new KisTransport(c,mapper,(u,m,h,b)->{throw new java.net.SocketTimeoutException("synthetic-sensitive-input");},clock);assertThatThrownBy(()->t.call(KisTransport.Operation.PRICE,query(),Map.of(),"fake")).hasMessage("TRANSPORT_OR_JSON_ERROR");}
 @Test void budgetAndSessionExpire(){c.budget=1;var t=transport("{\"rt_cd\":\"0\"}",200);t.call(KisTransport.Operation.PRICE,query(),Map.of(),"fake");assertThatThrownBy(()->t.call(KisTransport.Operation.PRICE,query(),Map.of(),"fake")).hasMessage("REST_BUDGET");clock.now+=600001;assertThatThrownBy(()->t.call(KisTransport.Operation.PRICE,query(),Map.of(),"fake")).hasMessage("SESSION_ENDED");}
 String tokenJson(){return "{\"access_token\":\"synthetic-access\",\"expires_in\":86400,\"access_token_token_expired\":\"2026-11-26 10:00:00\"}";}
 @Test void concurrentTokenReuseSingleIssue()throws Exception{var t=transport(tokenJson(),200);var auth=new KisAuthService(t,c,clock);var pool=Executors.newFixedThreadPool(8);try{var jobs=new ArrayList<Future<String>>();for(int i=0;i<16;i++)jobs.add(pool.submit(auth::getAccessToken));for(var j:jobs)assertThat(j.get()).isEqualTo("synthetic-access");assertThat(t.status().get("tokenAttempts")).isEqualTo(1);}finally{pool.shutdownNow();}}
 @Test void missingExpiryIsNotAssumed(){var t=transport("{\"access_token\":\"synthetic\",\"expires_in\":86400}",200);assertThatThrownBy(()->new KisAuthService(t,c,clock).getAccessToken()).hasMessage("INVALID_TOKEN_EXPIRY");}
 @Test void expiredSoonDoesNotReissueBeyondBudget(){var t=transport(tokenJson().replace("86400","70").replace("2026-11-26 10:00:00","2026-11-25 10:01:10"),200);var a=new KisAuthService(t,c,clock);a.getAccessToken();clock.now+=11000;assertThatThrownBy(a::getAccessToken).hasMessage("TOKEN_BUDGET");}
 @Test void realVirtualHostsSeparate(){assertThat(c.host()).contains("openapi.");var v=new KisReadOnlyConfig();v.environment="VIRTUAL";assertThat(v.host()).contains("openapivts");assertThat(c.socket()).endsWith("21000");assertThat(v.socket()).endsWith("31000");}
 @Test void approvalOneIssueAndNoGuessAt12h(){var t=transport("{\"approval_key\":\"synthetic-approval\"}",200);var a=new KisAuthService(t,c,clock);assertThat(a.getApprovalKey()).isEqualTo(a.getApprovalKey());a.invalidateApprovalKey();assertThatThrownBy(a::getApprovalKey).hasMessage("APPROVAL_BUDGET");}
 ObjectNode row(String date,long price){var n=mapper.createObjectNode();n.put("stck_bsop_date",date);n.put("stck_oprc",price);n.put("stck_hgpr",price+5);n.put("stck_lwpr",price-5);n.put("stck_clpr",price);n.put("stck_prpr",price);n.put("acml_vol",100);n.put("cntg_vol",10);n.put("stck_cntg_hour","095900");return n;}
 @Test void dailySortDedup(){var rows=mapper.createArrayNode().add(row("20261124",100)).add(row("20261123",90)).add(row("20261124",100));var bars=KisBars.parse(rows,true,LocalDate.of(2026,11,1),LocalDate.of(2026,11,25),clock.millis());assertThat(bars).hasSize(2);assertThat(bars.get(0).close()).isEqualTo(90);assertThat(bars.get(1).volume()).isEqualTo(100);}
 @Test void duplicateConflictRejected(){var rows=mapper.createArrayNode().add(row("20261124",100)).add(row("20261124",110));assertThatThrownBy(()->KisBars.parse(rows,true,LocalDate.of(2026,11,1),LocalDate.of(2026,11,25),clock.millis())).hasMessage("Conflicting history duplicate");}
 @ParameterizedTest @ValueSource(strings={"stck_oprc","stck_hgpr","stck_lwpr","stck_clpr","acml_vol"}) void missingFieldsNotZero(String key){var r=row("20261124",100);r.remove(key);assertThatThrownBy(()->KisBars.parse(mapper.createArrayNode().add(r),true,LocalDate.of(2026,11,1),LocalDate.of(2026,11,25),clock.millis())).isInstanceOf(RuntimeException.class);}
 @Test void invalidOhlcFutureAndCount(){assertThatThrownBy(()->new KisBars.Bar(100,10,9,8,10,1L,true)).isInstanceOf(IllegalArgumentException.class);var rows=mapper.createArrayNode().add(row("20261126",100));assertThatThrownBy(()->KisBars.parse(rows,true,LocalDate.of(2026,11,1),LocalDate.of(2026,11,30),clock.millis())).isInstanceOf(IllegalArgumentException.class);for(int i=0;i<101;i++)rows.add(row("20261124",100));assertThatThrownBy(()->KisBars.parse(rows,true,LocalDate.of(2026,11,1),LocalDate.of(2026,11,30),clock.millis())).hasMessage("Invalid history count");}
 @Test void currentMinuteVolumeUnknown(){var r=row("20261125",100);r.put("stck_cntg_hour","100000");var bars=KisBars.parse(mapper.createArrayNode().add(r),false,LocalDate.of(2026,11,25),LocalDate.of(2026,11,25),clock.millis());assertThat(bars.get(0).volume()).isNull();assertThat(bars.get(0).complete()).isFalse();}
 @ParameterizedTest @ValueSource(ints={5,10,20,60,120}) void independentArithmeticSma(int period){List<KisBars.Bar> bars=new ArrayList<>();for(int i=1;i<=120;i++)bars.add(new KisBars.Bar(i, i,i,i,i,1L,true));assertThat(KisBars.sma(bars).get(period)).isCloseTo((121-period+120)/2.0,within(0.0000001));}
 @Test void insufficientSmaNoZero(){assertThat(KisBars.sma(List.of(new KisBars.Bar(1,10,10,10,10,1L,true)))).isEmpty();}
 @Test void calendarNeverInventsOpen(){assertThat(KisBars.market(clock.millis())).isEqualTo("TRADING_DAY_UNCONFIRMED");assertThat(KisBars.market(Instant.parse("2026-11-28T01:00:00Z").toEpochMilli())).isEqualTo("WEEKEND");assertThat(KisBars.market(Instant.parse("2026-11-25T08:00:00Z").toEpochMilli())).isEqualTo("AFTER_CLOSE");}
 @Test void subscriptionsExcludeTradingAndUseTypeTwo(){assertThat(KisWebSocketService.subscription("synthetic","005930","2","H0STCNT0").toString()).contains("tr_type=2");assertThatThrownBy(()->KisWebSocketService.subscription("synthetic","005930","0","H0STCNT0")).isInstanceOf(IllegalArgumentException.class);assertThatThrownBy(()->KisWebSocketService.subscription("synthetic","005930","1","H0STCNI0")).isInstanceOf(IllegalArgumentException.class);}
 @Test void feedDoesNotDoubleCumulativeOrAcceptOld(){var feed=new KisFeed(mock(SimpMessagingTemplate.class),c);feed.connection("CONNECTED");long n=clock.millis();var a=new KisFrameParser.Event("005930",n,100,0,0,1000,"OPEN",null,5);assertThat(feed.accept(a,n)).isTrue();assertThat(feed.accept(a,n)).isFalse();feed.accept(new KisFrameParser.Event("005930",n+1000,101,0,0,1010,"OPEN",null,10),n+1000);assertThat(feed.minuteBars().get(0).volume()).isEqualTo(15);assertThat(feed.accept(new KisFrameParser.Event("005930",n-30000,100,0,0,500,"OPEN",null,5),n)).isFalse();feed.connection("CONNECTED");feed.accept(new KisFrameParser.Event("005930",n+2000,102,0,0,2000,"OPEN",null,3),n+2000);assertThat(feed.minuteBars().get(0).volume()).isEqualTo(3);}
 @Test void websocketConnectFailureBoundedNoRealSocket()throws Exception{
  var t=mock(KisTransport.class);when(t.active()).thenReturn(true);var auth=mock(KisAuthService.class);when(auth.getApprovalKey()).thenReturn("synthetic");var calls=new AtomicInteger();var ws=new KisWebSocketService(auth,t,c,new KisFeed(mock(SimpMessagingTemplate.class),c),mapper,(h,u)->{calls.incrementAndGet();return CompletableFuture.failedFuture(new RuntimeException());});
  for(int i=0;i<6;i++){ReflectionTestUtils.setField(ws,"nextAttempt",0L);ReflectionTestUtils.invokeMethod(ws,"tick");}assertThat(calls).hasValue(3);ws.close();
 }
 @Test void websocketAckPingAndUnsubscribe()throws Exception{
  var t=mock(KisTransport.class);when(t.active()).thenReturn(true);var auth=mock(KisAuthService.class);when(auth.getApprovalKey()).thenReturn("synthetic");var socket=mock(WebSocketSession.class);when(socket.isOpen()).thenReturn(true);var feed=new KisFeed(mock(SimpMessagingTemplate.class),c);var ws=new KisWebSocketService(auth,t,c,feed,mapper,(h,u)->CompletableFuture.completedFuture(socket));ws.subscribeToStock("005930");ReflectionTestUtils.invokeMethod(ws,"tick");
  var handler=ws.handler(1);handler.handleMessage(socket,new TextMessage("{\"header\":{\"tr_id\":\"PINGPONG\"}}"));verify(socket).sendMessage(isA(PongMessage.class));
  for(String tr:List.of("H0STCNT0","H0STASP0"))handler.handleMessage(socket,new TextMessage("{\"header\":{\"tr_id\":\""+tr+"\",\"tr_key\":\"005930\"},\"body\":{\"rt_cd\":\"0\"}}"));assertThat(feed.status().get("acknowledged")).isEqualTo(2);ws.unsubscribe("005930");ReflectionTestUtils.invokeMethod(ws,"tick");verify(socket,times(5)).sendMessage(any());assertThat(feed.status().get("acknowledged")).isEqualTo(0);
  for(String tr:List.of("H0STCNT0","H0STASP0"))handler.handleMessage(socket,new TextMessage(mapper.writeValueAsString(Map.of("header",Map.of("tr_id",tr,"tr_key","005930"),"body",Map.of("rt_cd","0")))));
  assertThat(feed.status().get("acknowledged")).isEqualTo(0);
  ws.subscribeToStock("005930");ReflectionTestUtils.invokeMethod(ws,"tick");
  for(String tr:List.of("H0STCNT0","H0STASP0"))handler.handleMessage(socket,new TextMessage(mapper.writeValueAsString(Map.of("header",Map.of("tr_id",tr,"tr_key","005930"),"body",Map.of("rt_cd","0")))));
  assertThat(feed.status().get("acknowledged")).isEqualTo(2);ws.close();verify(socket).close();
 }

 @Test void environmentChangeCannotReuseToken(){var a=new KisAuthService(transport(tokenJson(),200),c,clock);a.getAccessToken();c.environment="VIRTUAL";assertThatThrownBy(a::getAccessToken).hasMessage("ENVIRONMENT_CHANGED");}
 @Test void dailyThreeWindowsAdjustedBoundedAndCached(){
  var t=mock(KisTransport.class);when(t.active()).thenReturn(true);var a=mock(KisAuthService.class);when(a.getAccessToken()).thenReturn("synthetic");var windows=new ArrayList<LocalDate>();
  when(t.call(eq(KisTransport.Operation.DAILY),anyMap(),anyMap(),anyString())).thenAnswer(inv->{Map<String,String> q=inv.getArgument(1);assertThat(q.get("FID_ORG_ADJ_PRC")).isEqualTo("0");LocalDate end=LocalDate.parse(q.get("FID_INPUT_DATE_2"),java.time.format.DateTimeFormatter.BASIC_ISO_DATE);windows.add(end);var rows=mapper.createArrayNode();for(int j=0;j<100;){if(end.getDayOfWeek().getValue()<=5){rows.add(row(end.format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE),100+j));j++;}end=end.minusDays(1);}return mapper.createObjectNode().set("output2",rows);});
  var p=new KisReadOnlyProvider(t,a,c);var result=p.history("005930","1d");assertThat((List<?>)result.get("bars")).hasSize(240);assertThat(result.get("sufficientForSma120")).isEqualTo(true);assertThat(windows).hasSize(3);assertThat(windows.get(1)).isBefore(windows.get(0));assertThat(windows.get(2)).isBefore(windows.get(1));assertThat(p.history("005930","1d")).isSameAs(result);verify(t,times(3)).call(any(),anyMap(),anyMap(),anyString());assertThatThrownBy(()->p.history("000660","1d")).hasMessage("Symbol not enabled");
 }
 @Test void historyKeepsTransportModeSeparateFromProviderIdentity() {
  var synthetic = new KisReadOnlyConfig() {
   @Override public String displaySource() { return "SYNTHETIC"; }
  };
  synthetic.enabled=true; synthetic.key=c.key; synthetic.secret=c.secret;
  var transport = mock(KisTransport.class);
  when(transport.active()).thenReturn(true);
  var auth = mock(KisAuthService.class);
  when(auth.getAccessToken()).thenReturn("fixture");
  var response = mapper.createObjectNode();
  response.putArray("output2");
  when(transport.call(any(),anyMap(),anyMap(),anyString())).thenReturn(response);
  for (var config : List.of(c, synthetic)) {
   var history = new KisReadOnlyProvider(transport,auth,config,clock).history("005930","1d");
   assertThat(history).containsEntry("mode","LIVE")
       .containsEntry("source",config == synthetic ? "SYNTHETIC" : "LIVE")
       .containsEntry("provider",config == synthetic ? "SYNTHETIC" : "KIS_"+config.environment);
  }
 }
 @Test void repeatedDailyWindowRejected(){var t=mock(KisTransport.class);when(t.active()).thenReturn(true);var a=mock(KisAuthService.class);when(a.getAccessToken()).thenReturn("synthetic");String day=LocalDate.now(KisBars.SEOUL).minusDays(1).format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE);when(t.call(any(),anyMap(),anyMap(),anyString())).thenReturn(mapper.createObjectNode().set("output2",mapper.createArrayNode().add(row(day,100))));assertThatThrownBy(()->new KisReadOnlyProvider(t,a,c).history("005930","1d")).hasMessage("History date outside request");verify(t,times(2)).call(any(),anyMap(),anyMap(),anyString());}
 @Test void snapshotMissingPriceAndCrossSymbolRejected(){var t=mock(KisTransport.class);when(t.active()).thenReturn(true);var a=mock(KisAuthService.class);when(a.getAccessToken()).thenReturn("synthetic");var bad=mapper.createObjectNode();bad.putObject("output").put("stck_shrn_iscd","000660");when(t.call(any(),anyMap(),anyMap(),anyString())).thenReturn(bad);var p=new KisReadOnlyProvider(t,a,c);assertThatThrownBy(()->p.snapshot("005930")).hasMessage("Symbol mismatch");assertThatThrownBy(()->p.snapshot("D00001")).hasMessage("Symbol not enabled");}
 @Test void snapshotClockDoesNotTurnIntoTrade(){var t=mock(KisTransport.class);when(t.active()).thenReturn(true);var a=mock(KisAuthService.class);when(a.getAccessToken()).thenReturn("synthetic");var price=mapper.createObjectNode();price.putObject("output").put("stck_prpr","100").put("stck_oprc","98").put("stck_hgpr","102").put("stck_lwpr","97").put("prdy_vrss","2").put("prdy_ctrt","2.04").put("acml_vol","1000");var book=mapper.createObjectNode();var b=book.putObject("output1");for(int j=1;j<=10;j++){b.put("askp"+j,100+j);b.put("bidp"+j,100-j);b.put("askp_rsqn"+j,10);b.put("bidp_rsqn"+j,20);}when(t.call(eq(KisTransport.Operation.PRICE),anyMap(),anyMap(),anyString())).thenReturn(price);when(t.call(eq(KisTransport.Operation.BOOK),anyMap(),anyMap(),anyString())).thenReturn(book);var p=new KisReadOnlyProvider(t,a,c);var result=p.snapshot("005930");assertThat(result.get("kind")).isEqualTo("REST_SNAPSHOT_NOT_TRADE");assertThat(result.get("sourceTime")).isNull();assertThat(p.snapshot("005930")).isSameAs(result);verify(t,times(2)).call(any(),anyMap(),anyMap(),anyString());}
 @Test void reconnectResubscribesOnceAndFencesOldSession()throws Exception{
  var t=mock(KisTransport.class);when(t.active()).thenReturn(true);var a=mock(KisAuthService.class);when(a.getApprovalKey()).thenReturn("synthetic");var first=mock(WebSocketSession.class);var second=mock(WebSocketSession.class);when(first.isOpen()).thenReturn(true);when(second.isOpen()).thenReturn(true);var count=new AtomicInteger();var feed=new KisFeed(mock(SimpMessagingTemplate.class),c);var ws=new KisWebSocketService(a,t,c,feed,mapper,(h,u)->CompletableFuture.completedFuture(count.getAndIncrement()==0?first:second));ws.subscribeToStock("005930");ReflectionTestUtils.invokeMethod(ws,"tick");ws.handler(1).afterConnectionClosed(first,CloseStatus.SERVER_ERROR);ReflectionTestUtils.setField(ws,"nextAttempt",0L);ReflectionTestUtils.invokeMethod(ws,"tick");ReflectionTestUtils.invokeMethod(ws,"tick");verify(second,times(2)).sendMessage(any());ws.handler(1).handleMessage(first,new TextMessage("{\"header\":{\"tr_id\":\"PINGPONG\"}}"));verify(first,times(2)).sendMessage(any());ws.close();
 }
 @Test void websocketOffAndPlaintextGateMakeNoConnection(){c.websocket=true;c.plaintext=false;var connector=mock(KisWebSocketService.Connector.class);var ws=new KisWebSocketService(mock(KisAuthService.class),mock(KisTransport.class),c,new KisFeed(mock(SimpMessagingTemplate.class),c),mapper,connector);ws.connect();verifyNoInteractions(connector);ws.close();}

 @Test void minutePaginationUsesPastCursorAndFourCalls(){
  clock.now=Instant.parse("2026-11-25T03:00:00Z").toEpochMilli();var t=mock(KisTransport.class);when(t.active()).thenReturn(true);var a=mock(KisAuthService.class);when(a.getAccessToken()).thenReturn("synthetic");var cursors=new ArrayList<String>();
  when(t.call(eq(KisTransport.Operation.MINUTE),anyMap(),anyMap(),anyString())).thenAnswer(inv->{Map<String,String> q=inv.getArgument(1);String cursor=q.get("FID_INPUT_HOUR_1");cursors.add(cursor);assertThat(q.get("FID_PW_DATA_INCU_YN")).isEqualTo("N");var time=LocalTime.parse(cursor,java.time.format.DateTimeFormatter.ofPattern("HHmmss")).withSecond(0);var rows=mapper.createArrayNode();for(int j=0;j<30;j++){var n=row("20261125",100+j);n.put("stck_cntg_hour",time.minusMinutes(j).format(java.time.format.DateTimeFormatter.ofPattern("HHmmss")));rows.add(n);}return mapper.createObjectNode().set("output2",rows);});
  var result=new KisReadOnlyProvider(t,a,c,clock).history("005930","1m");assertThat((List<?>)result.get("bars")).hasSize(120);assertThat(cursors).containsExactly("120000","113059","110059","103059");assertThat(result.get("sma")).isEqualTo(Map.of());
 }
 @Test void websocketMissingAckReconnectsWithoutDuplicatingSubscriptions()throws Exception{
  var t=mock(KisTransport.class);when(t.active()).thenReturn(true);var a=mock(KisAuthService.class);when(a.getApprovalKey()).thenReturn("synthetic");var socket=mock(WebSocketSession.class);when(socket.isOpen()).thenReturn(true);var feed=new KisFeed(mock(SimpMessagingTemplate.class),c);var ws=new KisWebSocketService(a,t,c,feed,mapper,(h,u)->CompletableFuture.completedFuture(socket));ws.subscribeToStock("005930");ReflectionTestUtils.invokeMethod(ws,"tick");ReflectionTestUtils.setField(ws,"subscriptionAt",System.currentTimeMillis()-11000);ReflectionTestUtils.invokeMethod(ws,"tick");assertThat(feed.status().get("connection")).isEqualTo("RECONNECTING");verify(socket,times(2)).sendMessage(any());ws.close();
 }

 @Test void telemetrySeparatesParseAcceptancePublishAndRejection()throws Exception{
  var feed=new KisFeed(mock(SimpMessagingTemplate.class),c);feed.connection("CONNECTED");long n=clock.millis();feed.frame("H0STCNT0",2);feed.parsed("H0STCNT0",2);
  var e=new KisFrameParser.Event("005930",n,100,0,0,1000,"OPEN",null,5);
  feed.accept(e,n);feed.accept(e,n);feed.accept(e,n+20001);feed.accept(e,n-2001);
  feed.accept(new KisFrameParser.Event("000660",n,100,0,0,1000,"OPEN",null,5),n);
  var json=mapper.valueToTree(feed.status()).path("telemetry").path("channels").path("trade");
  assertThat(json.path("rawFrames").asLong()).isEqualTo(1);assertThat(json.path("parsedRecords").asLong()).isEqualTo(2);
  assertThat(json.path("feedAccepted").asLong()).isEqualTo(1);assertThat(json.path("stompPublished").asLong()).isEqualTo(1);
  for(String reason:List.of("symbol","stale","future","duplicateOrOrder"))assertThat(json.path("drops").path(reason).asLong()).isEqualTo(1);
  feed.frame("private-payload",Integer.MAX_VALUE);feed.parseRejected("private-payload");
  assertThat(mapper.writeValueAsString(feed.status())).doesNotContain("private-payload","price","volume");
  assertThat(mapper.valueToTree(feed.status()).path("telemetry").path("channels").size()).isEqualTo(3);
 }
 @Test void telemetryTracksMinuteBoundaryAndLifecycle(){
  var feed=new KisFeed(mock(SimpMessagingTemplate.class),c);long n=clock.millis();feed.attempt();feed.connection("CONNECTED");feed.heartbeat();
  feed.accept(new KisFrameParser.Event("005930",n,100,0,0,1000,"OPEN",null,5),n);
  feed.accept(new KisFrameParser.Event("005930",n+61000,101,0,0,1010,"OPEN",null,2),n+61000);
  feed.unsubscribed();feed.unsubscribed();feed.connection("STOPPED");
  var t=mapper.valueToTree(feed.status()).path("telemetry");assertThat(t.path("minuteUpdates").asLong()).isEqualTo(2);assertThat(t.path("minuteBoundaries").asLong()).isEqualTo(1);assertThat(t.path("unsubscribeSent").asLong()).isEqualTo(2);assertThat(t.path("endedAt").asLong()).isPositive();
 }
 @Test void malformedProviderDateCannotLeakThroughHttp()throws Exception{
  var provider=mock(KisReadOnlyProvider.class);when(provider.history("005930","1d")).thenThrow(new java.time.format.DateTimeParseException("synthetic-private-payload","synthetic-private-payload",0));
  var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(new KisReadOnlyController(provider,mock(KisFeed.class))).build();
  var result=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/market/kis/chart").param("code","005930").param("interval","1d")).andReturn();
  assertThat(result.getResponse().getStatus()).isEqualTo(400);assertThat(result.getResponse().getContentAsString()).contains("INVALID_MARKET_DATA").doesNotContain("synthetic-private-payload");assertThat(result.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
 }
}
