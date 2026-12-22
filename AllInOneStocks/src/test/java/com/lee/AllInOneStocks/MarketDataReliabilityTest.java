package com.lee.AllInOneStocks;
import com.lee.AllInOneStocks.service.*;
import com.lee.AllInOneStocks.global.websocket.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import java.time.*;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

class MarketDataReliabilityTest {
 MarketDataService market;
 long now=Instant.parse("2026-11-19T01:00:00Z").toEpochMilli();
 @BeforeEach void setup(){
  market=new MarketDataService(mock(StringRedisTemplate.class),new ObjectMapper(),mock(SimpMessagingTemplate.class));
  ReflectionTestUtils.setField(market,"mode","DEMO");
  ReflectionTestUtils.setField(market,"maxAge",20000L);
  ReflectionTestUtils.setField(market,"futureTolerance",2000L);
  market.connection(true,"DEMO_RUNNING");
 }
 MarketQuote quote(String code,long price,String source,long time,String generation){
  return new MarketQuote(code,price,"100000",100,0.1,100,source,time,now,now,true,"CONNECTED","OPEN",generation);
 }
 String generation(){return (String)ReflectionTestUtils.getField(market,"generation");}
 @Test void freshQuoteAllowed(){market.validate(quote("005930",100,"DEMO",now,generation()),"005930",now,true);}
 @ParameterizedTest @ValueSource(longs={0,-1,Long.MIN_VALUE})
 void invalidPrice(long price){assertThatThrownBy(()->market.validate(quote("005930",price,"DEMO",now,generation()),"005930",now,true)).isInstanceOf(IllegalArgumentException.class);}
 @ParameterizedTest @ValueSource(longs={-20001,2001,-86400000})
 void staleOrFuture(long delta){assertThatThrownBy(()->market.validate(quote("005930",100,"DEMO",now+delta,generation()),"005930",now,true)).isInstanceOf(IllegalArgumentException.class);}
 @Test void sourceAndCodeMismatch(){
  assertThatThrownBy(()->market.validate(quote("005930",100,"LIVE",now,generation()),"005930",now,true)).isInstanceOf(IllegalArgumentException.class);
  assertThatThrownBy(()->market.validate(quote("000660",100,"DEMO",now,generation()),"005930",now,true)).isInstanceOf(IllegalArgumentException.class);
 }
 @Test void disconnectAndNewSessionInvalidateOldQuote(){
  var q=quote("005930",100,"DEMO",now,generation());market.connection(false,"DISCONNECTED");
  assertThatThrownBy(()->market.validate(q,"005930",now,true)).isInstanceOf(IllegalArgumentException.class);
  market.connection(true,"CONNECTED");
  assertThatThrownBy(()->market.validate(q,"005930",now,true)).isInstanceOf(IllegalArgumentException.class);
 }
 String[] trade(){String[] f=new String[47];Arrays.fill(f,"0");f[0]="005930";f[1]="100000";f[2]="70000";f[3]="5";f[4]="-100";f[5]="-0.14";f[13]="1234";f[33]="20261119";f[35]="N";return f;}
 String frame(String[] f){return "0|H0STCNT0|001|"+String.join("^",f);}
 @Test void officialTradeIndicesAndMultiRecord(){
  var parser=new KisFrameParser();var f=trade();String raw=String.join("^",f);
  var events=parser.parse("0|H0STCNT0|002|"+raw+"^"+raw,now);
  assertThat(events).hasSize(2);var e=events.get(0);
  assertThat(e.price()).isEqualTo(70000);assertThat(e.change()).isEqualTo(-100);
  assertThat(e.rate()).isEqualTo(-0.14);assertThat(e.volume()).isEqualTo(1234);assertThat(e.timestamp()).isEqualTo(now);
 }
 @Test void officialBookIndices(){
  String[] f=new String[63];Arrays.fill(f,"0");f[0]="005930";f[1]="100000";f[3]="70100";f[13]="70000";f[23]="40";f[33]="50";
  var e=new KisFrameParser().parse("0|H0STASP0|001|"+String.join("^",f),now).get(0);
  assertThat(e.book().get("askLevels").toString()).contains("70100","40");
  assertThat(e.book().get("bidLevels").toString()).contains("70000","50");
 }
 @ParameterizedTest @ValueSource(strings={"", "0|H0STCNT0|001|a^b", "1|H0STCNT0|001|x", "0|UNKNOWN|001|x", "0|H0STCNT0|000|x"})
 void malformed(String frame){assertThatThrownBy(()->new KisFrameParser().parse(frame,now)).isInstanceOf(RuntimeException.class);}
 @Test void badTimeAndNaN(){var f=trade();f[1]="256100";assertThatThrownBy(()->new KisFrameParser().parse(frame(f),now)).isInstanceOf(RuntimeException.class);f[1]="100000";f[5]="NaN";assertThatThrownBy(()->new KisFrameParser().parse(frame(f),now)).isInstanceOf(RuntimeException.class);}
 @Test void rejectedRecordDoesNotDiscardNextRecord() throws Exception {
  MarketDataService mocked=mock(MarketDataService.class);
  when(mocked.accept(eq("LIVE"),eq("005930"),eq(1L),anyLong(),anyLong(),anyLong(),anyLong(),anyDouble(),anyString())).thenThrow(new IllegalArgumentException("stale"));
  var handler=new KisWebSocketHandler(mocked,new ObjectMapper(),()->{},()->{},code->true,()->true);
  var first=trade();first[2]="1";var second=trade();second[2]="2";
  handler.handleTextMessage(mock(org.springframework.web.socket.WebSocketSession.class),
    new org.springframework.web.socket.TextMessage("0|H0STCNT0|002|"+String.join("^",first)+"^"+String.join("^",second)));
  verify(mocked).rejected();
  verify(mocked).accept(eq("LIVE"),eq("005930"),eq(2L),anyLong(),anyLong(),anyLong(),anyLong(),anyDouble(),anyString());
 }
 @Test void boundedBackoff(){assertThat(KisWebSocketService.backoff(1)).isEqualTo(2000);assertThat(KisWebSocketService.backoff(7)).isEqualTo(60000);assertThat(KisWebSocketService.backoff(100)).isEqualTo(300000);}
}
