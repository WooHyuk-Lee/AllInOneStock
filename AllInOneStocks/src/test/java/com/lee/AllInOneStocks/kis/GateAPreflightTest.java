package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lee.AllInOneStocks.service.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import static com.lee.AllInOneStocks.kis.KisTransport.Operation.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GateAPreflightTest {
    @TempDir Path dir;
    final ObjectMapper json=new ObjectMapper();
    final KisReadOnlyConfig config=new KisReadOnlyConfig();
    final KisReadOnlyTest.MutableClock clock=new KisReadOnlyTest.MutableClock();
    final LocalDate day=LocalDate.of(2026,11,25);
    final KrxSessionPolicy schedule=new KrxSessionPolicy(Map.of(day,KrxSessionPolicy.Day.regular()));
    final Map<String,String> priceQuery=Map.of("FID_INPUT_ISCD","005930","FID_COND_MRKT_DIV_CODE","J");
    final List<java.net.URI> calls=new ArrayList<>();
    Map<String,String> headers;
    String method;
    String body="{\"rt_cd\":\"0\",\"output\":[]}";
    String continuation="";
    int http=200;
    KisTransport transport;
    KisReadOnlyProvider provider;
    @BeforeEach void setup(){
        config.gateSessionId=UUID.randomUUID().toString();config.gateA=true;config.gateDate=day.toString();config.controlDir=dir.toString();
        config.enabled=true;config.key="fixture";config.secret="fixture";
        transport=new KisTransport(config,json,(uri,m,h,b)->{
            calls.add(uri);headers=h;method=m;clock.now+=1001;
            if(http==0)throw new java.net.SocketTimeoutException();
            return new KisTransport.Reply(http,body.getBytes(java.nio.charset.StandardCharsets.UTF_8),continuation);
        },clock);
        var auth=mock(KisAuthService.class);when(auth.getAccessToken()).thenReturn("fixture");
        provider=new KisReadOnlyProvider(transport,auth,config,clock);
    }
    void status(KisTransport.Operation op){transport.call(op,KisTransport.statusQuery(op,"20261125"),Map.of(),"fixture");}
    @ParameterizedTest @ValueSource(strings={"more","wrong-day","invalid-flag","business-error"})
    void invalidPhysicalPageCannotReleasePersistentConflict(String which){
        var checks=new PaperScheduleChecks(PaperScheduleChecksTest.database());
        var calendar=new KrxSessionPolicy(Map.of(day,KrxSessionPolicy.Day.regular()),checks);
        var prior=calendar.beginCheck(config.environment,clock.millis());
        calendar.completeCheck(prior,clock.millis(),false);
        body="{\"rt_cd\":\"0\",\"output\":[{\"bass_dt\":\"20261125\",\"bzdy_yn\":\"Y\",\"tr_day_yn\":\"Y\",\"opnd_yn\":\"Y\",\"sttl_day_yn\":\"Y\"}]}";
        switch(which){
            case "more" -> continuation="M";
            case "wrong-day" -> body=body.replace("20261125","20261124");
            case "invalid-flag" -> body=body.replace("\"opnd_yn\":\"Y\"","\"opnd_yn\":\"?\"");
            case "business-error" -> body=body.replace("\"rt_cd\":\"0\"","\"rt_cd\":\"1\"");
        }
        assertThatThrownBy(()->provider.marketCheck(HOLIDAY,calendar)).isInstanceOf(RuntimeException.class);
        assertThat(calendar.scheduleDecision(config.environment,clock.millis()).denial()).isEqualTo("SCHEDULE_CONFLICT");
    }

    @Test void openingFlagsAndBudgetAcrossCacheAndRestart(){
        body="{\"rt_cd\":\"0\",\"output\":[{\"bass_dt\":\"20261125\",\"bzdy_yn\":\"Y\",\"tr_day_yn\":\"Y\",\"opnd_yn\":\"N\",\"sttl_day_yn\":\"N\"}]}";
        var db=PaperScheduleChecksTest.database();
        var schedule=new KrxSessionPolicy(Map.of(day,KrxSessionPolicy.Day.regular()),new PaperScheduleChecks(db));
        assertThat(provider.marketCheck(HOLIDAY,schedule)).containsEntry("reviewAgreement","CONFLICT").containsEntry("executionApproved",false);
        assertThat(provider.marketCheck(HOLIDAY,schedule)).containsKey("flags");
        assertThat(calls).hasSize(1);
        assertThat(schedule.scheduleDecision(config.environment,clock.millis())).isEqualTo(new PaperScheduleChecks.Decision(1,"SCHEDULE_CONFLICT"));
        assertThat(calls.get(0).getRawQuery()).isEqualTo("BASS_DT=20261125&CTX_AREA_FK=&CTX_AREA_NK=");
        assertThat(calls.get(0).getPath()).isEqualTo("/uapi/domestic-stock/v1/quotations/chk-holiday");
        assertThat(method).isEqualTo("GET");assertThat(headers).containsEntry("tr_id","CTCA0903R");
        setup();assertThatThrownBy(()->status(HOLIDAY)).hasMessage("DAILY_LEDGER_BLOCKED");assertThat(calls).hasSize(1);
    }
    @Test void viHistoryUsesEightFixedFieldsAndNeverPermitsExecution(){
        assertThat(provider.marketCheck(VI_HISTORY,schedule)).containsEntry("events",0).containsEntry("currentVi","UNKNOWN").containsEntry("executionApproved",false);
        assertThat(calls.get(0).getRawQuery()).isEqualTo("FID_COND_SCR_DIV_CODE=20139&FID_DIV_CLS_CODE=0&FID_INPUT_DATE_1=20261125&FID_INPUT_ISCD=005930&FID_MRKT_CLS_CODE=K&FID_RANK_SORT_CLS_CODE=0&FID_TRGT_CLS_CODE=&FID_TRGT_EXLS_CLS_CODE=");
        assertThat(calls.get(0).getPath()).endsWith("/inquire-vi-status");assertThat(headers).containsEntry("tr_id","FHPST01390000");
        assertThatThrownBy(()->status(VI_HISTORY)).hasMessage("OPERATION_BUDGET");
    }
    @Test void strictFourOperationsAndNoChart(){
        for(var op:List.of(PRICE,BOOK)){transport.call(op,priceQuery,Map.of(),"fixture");
            assertThatThrownBy(()->transport.call(op,priceQuery,Map.of(),"fixture")).hasMessage("OPERATION_BUDGET");}
        status(HOLIDAY);status(VI_HISTORY);
        for(String interval:List.of("1m","1d"))assertThatThrownBy(()->provider.history("005930",interval)).hasMessage("HISTORY_BUDGET_ZERO");
        assertThatThrownBy(()->transport.call(DAILY,Map.of(),Map.of(),"fixture")).hasMessage("HISTORY_BUDGET_ZERO");
        assertThat(calls).hasSize(4);
    }
    @ParameterizedTest @ValueSource(strings={"M","F","unexpected"})
    void continuationDoesNotFetchOrKeepPartialPage(String header){
        continuation=header;assertThatThrownBy(()->provider.marketCheck(VI_HISTORY,schedule)).hasMessage("INCOMPLETE_PAGE");
        assertThatThrownBy(()->status(VI_HISTORY)).hasMessage("OPERATION_BUDGET");assertThat(calls).hasSize(1);
    }
    @ParameterizedTest @ValueSource(strings={"off","virtual","other-day","legacy","bad-symbol","bad-query","unreviewed"})
    void failBeforeWire(String why){
        var q=new HashMap<>(KisTransport.statusQuery(VI_HISTORY,"20261125"));
        switch(why){case "off"->config.enabled=false;case "virtual"->config.environment="VIRTUAL";case "other-day"->config.gateDate="2026-11-26";
          case "legacy"->config.gateA=false;case "bad-symbol"->q.put("FID_INPUT_ISCD","000660");case "bad-query"->q.put("account","");default->{}}
        assertThatThrownBy(()->{if(why.equals("unreviewed"))provider.marketCheck(VI_HISTORY,new KrxSessionPolicy());
              else transport.call(VI_HISTORY,q,Map.of(),"fixture");}).isInstanceOf(KisTransport.Failure.class);
        assertThat(calls).isEmpty();
    }
    @ParameterizedTest @CsvSource({"301,HTTP_ERROR","401,AUTH_FAILED","403,AUTH_FAILED","429,RATE_LIMITED","0,TRANSPORT_OR_JSON_ERROR","503,HTTP_ERROR"})
    void failedCallsConsumeAttempt(int code,String expected){
        http=code;assertThatThrownBy(()->status(VI_HISTORY)).hasMessage(expected);
        assertThatThrownBy(()->status(VI_HISTORY)).isInstanceOf(KisTransport.Failure.class);assertThat(calls).hasSize(1);
    }
    @Test void restartCannotReuseApprovedSession(){
        String id=config.gateSessionId;status(VI_HISTORY);
        setup();config.gateSessionId=id;
        assertThatThrownBy(()->status(VI_HISTORY)).hasMessage("SESSION_LEDGER_BLOCKED");
        assertThat(calls).hasSize(1);
    }
    @Test void wrongMethodTrHostPathRejected(){
        for(var op:List.of(HOLIDAY,VI_HISTORY)){
            assertThatThrownBy(()->KisTransport.boundary(config.host(),"POST",op.path,op.tr)).hasMessage("READ_ONLY_BOUNDARY");
            assertThatThrownBy(()->KisTransport.boundary(config.host(),"GET",op.path,PRICE.tr)).hasMessage("READ_ONLY_BOUNDARY");
            assertThatThrownBy(()->KisTransport.boundary("https://openapivts.koreainvestment.com:29443","GET",op.path,op.tr)).hasMessage("READ_ONLY_BOUNDARY");
            assertThatThrownBy(()->KisTransport.boundary(config.host(),"GET","/uapi/domestic-stock/v1/trading/order-cash",op.tr)).hasMessage("READ_ONLY_BOUNDARY");
        }
    }
    @Test void oversizedResponse(){body=" ".repeat(1048577);assertThatThrownBy(()->status(VI_HISTORY)).hasMessage("RESPONSE_TOO_LARGE");}
    @Test void successMustBeStringZero(){body="{\"rt_cd\":0,\"output\":[]}";assertThatThrownBy(()->status(VI_HISTORY)).hasMessage("BUSINESS_ERROR");}
    @Test void duplicateViRejected(){
        String row="{\"mksc_shrn_iscd\":\"005930\",\"bsop_date\":\"20261125\",\"cntg_vi_hour\":\"102030\",\"vi_cls_code\":\"unmapped\"}";
        body="{\"rt_cd\":\"0\",\"output\":["+row+","+row+"]}";
        assertThatThrownBy(()->provider.marketCheck(VI_HISTORY,schedule)).hasMessage("Invalid or duplicate VI event");
    }

    static TextMessage ack(String tr,String code,String result){
        return new TextMessage("{\"header\":{\"tr_id\":\""+tr+"\",\"tr_key\":\""+code+"\"},\"body\":{\"rt_cd\":\""+result+"\"}}");
    }
    @Test void threeSubscriptionsRequireOwnAckAndOneOperatorReconnect() throws Exception {
        var sockets=new ArrayList<WebSocketSession>();var handlers=new ArrayList<TextWebSocketHandler>();
        config.gateDate=LocalDate.now(KisBars.SEOUL).toString();
        var auth=mock(KisAuthService.class);when(auth.getApprovalKey()).thenReturn("fixture");
        var feed=new KisFeed(mock(SimpMessagingTemplate.class),config);
        var ws=new KisWebSocketService(auth,transport,config,feed,json,(h,u)->{
            var s=mock(WebSocketSession.class);when(s.isOpen()).thenReturn(true);
            sockets.add(s);handlers.add(h);return CompletableFuture.completedFuture(s);});
        ws.subscribeToStock("005930");
        String tr="H0STMKO0", row="005930^N^^?^?^^^?^?^^?";
        try{
            ReflectionTestUtils.invokeMethod(ws,"tick");var first=sockets.get(0);var h=handlers.get(0);
            verify(first).sendMessage(argThat(m->m.getPayload().toString().contains(tr)&&m.getPayload().toString().contains("\"tr_type\":\"1\"")));
            h.handleMessage(first,ack(tr,"000660","0"));h.handleMessage(first,ack("H0STVIC0","005930","0"));
            var two=new TextMessage("0|"+tr+"|002|"+row+"^"+row);
            h.handleMessage(first,two);
            assertThat(feed.snapshot().subscriptions()).isEmpty();
            for(String channel:List.of("H0STCNT0","H0STASP0",tr))h.handleMessage(first,ack(channel,"005930","0"));
            h.handleMessage(first,two);h.handleMessage(first,new TextMessage("0|"+tr+"|1|short"));
            var telemetry=json.valueToTree(feed.status()).at("/telemetry");
            assertThat(telemetry.at("/channels/marketStatus/feedAccepted").asInt()).isEqualTo(2);
            assertThat(telemetry.at("/channels/marketStatus/parseRejectedFrames").asInt()).isOne();
            assertThat(telemetry.at("/marketStatusObservation/currentVi").asText()).isEqualTo("UNKNOWN");
            assertThat(telemetry.at("/statusCodes/halt").asText()).isEqualTo("N");
            assertThat(telemetry.at("/statusCodes/vi").asText()).isEqualTo("UNKNOWN");
            assertThat(feed.marketObservation()).isNull();
            Files.writeString(dir.resolve("reconnect-generation"),feed.generation());ReflectionTestUtils.invokeMethod(ws,"tick");
            ReflectionTestUtils.setField(ws,"nextAttempt",0L);ReflectionTestUtils.invokeMethod(ws,"tick");
            verify(first,times(3)).sendMessage(argThat(m->m.getPayload().toString().contains("\"tr_type\":\"2\"")));
            assertThat(sockets).hasSize(2);assertThat(feed.snapshot().subscriptions()).isEmpty();
            assertThat(json.valueToTree(feed.status()).at("/telemetry/marketStatusObservation/received").asBoolean()).isFalse();
            h.handleMessage(first,ack(tr,"005930","0"));h.handleMessage(first,two);assertThat(feed.snapshot().subscriptions()).isEmpty();
            var second=sockets.get(1);var secondHandler=handlers.get(1);
            secondHandler.handleMessage(second,ack(tr,"005930","0"));assertThat(feed.snapshot().subscriptions()).containsExactly(tr);
            secondHandler.afterConnectionClosed(second,CloseStatus.SERVER_ERROR);ReflectionTestUtils.setField(ws,"nextAttempt",0L);
            ReflectionTestUtils.invokeMethod(ws,"tick");assertThat(sockets).hasSize(2);
        }finally{ws.close();}
    }
    @Test void failedStatusAckEndsSession() throws Exception {
        config.gateDate=LocalDate.now(KisBars.SEOUL).toString();
        var auth=mock(KisAuthService.class);when(auth.getApprovalKey()).thenReturn("fixture");
        var socket=mock(WebSocketSession.class);when(socket.isOpen()).thenReturn(true);
        var feed=new KisFeed(mock(SimpMessagingTemplate.class),config);
        var ws=new KisWebSocketService(auth,transport,config,feed,json,(h,u)->CompletableFuture.completedFuture(socket));
        ws.subscribeToStock(config.symbol);ReflectionTestUtils.invokeMethod(ws,"tick");ws.handler(1).handleMessage(socket,ack("H0STMKO0","005930","1"));
        assertThat(feed.status()).containsEntry("connection","STOPPED");verify(socket).close();
    }
}
