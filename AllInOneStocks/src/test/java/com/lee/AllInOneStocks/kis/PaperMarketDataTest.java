package com.lee.AllInOneStocks.kis;

import com.lee.AllInOneStocks.global.websocket.KisFrameParser;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** All quotes, trading days and credentials here are synthetic, never captured provider data. */
class PaperMarketDataTest {
 static final String CODE="005930";
 static class Time extends Clock {long now=Instant.parse("2026-11-25T01:00:00Z").toEpochMilli();public Instant instant(){return Instant.ofEpochMilli(now);}public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId z){return this;}}
 Time clock;KisFeed feed;KisReadOnlyConfig config;SimpMessagingTemplate messages;
 List<Map<String,Object>> published;
 @BeforeEach void setup(){clock=new Time();config=new KisReadOnlyConfig();config.enabled=true;messages=mock(SimpMessagingTemplate.class);published=new ArrayList<>();doAnswer(i->{published.add(i.getArgument(1));return null;}).when(messages).convertAndSend(anyString(),any(Object.class));feed=new KisFeed(messages,config,new KrxSessionPolicy(Map.of(LocalDate.of(2026,11,25),KrxSessionPolicy.Day.regular())),clock);connect();}
 void connect(){feed.connection("CONNECTED");feed.acknowledged("H0STCNT0",feed.generation());feed.acknowledged("H0STASP0",feed.generation());}
 KisFrameParser.Event trade(long ts,long cumulative,long amount){return new KisFrameParser.Event(CODE,ts,100,0,0,cumulative,"OPEN",null,amount);}
 Map<String,Object> levels(long ask,long bid,long quantity){var a=new ArrayList<Map<String,Long>>();var b=new ArrayList<Map<String,Long>>();for(int i=0;i<10;i++){a.add(Map.of("price",ask==0?0:ask+i,"quantity",quantity));b.add(Map.of("price",bid==0?0:bid-i,"quantity",quantity));}return Map.of("askLevels",a,"bidLevels",b);}
 KisFrameParser.Event book(long ts,long ask,long quantity){return new KisFrameParser.Event(CODE,ts,0,0,0,0,"UNKNOWN",levels(ask,99,quantity),0);}
 void quotes(){assertThat(feed.accept(trade(clock.now,1000,5),clock.now)).isTrue();assertThat(feed.accept(book(clock.now,101,10),clock.now)).isTrue();}
 KisPriceContract.Candidate candidate(){return feed.candidate(CODE,KisPriceContract.Side.BUY);}
 @Test void sameSecondBookChangesAndQuantityAreDistinct(){long n=clock.now;assertThat(feed.accept(book(n,101,100),n)).isTrue();assertThat(feed.accept(book(n,102,80),n)).isTrue();assertThat(feed.accept(book(n,102,50),n)).isTrue();assertThat(feed.accept(book(n,102,50),n)).isFalse();assertThat(feed.accept(book(n-1,103,60),n)).isFalse();assertThat(published).hasSize(3);assertThat(published.stream().map(x->x.get("sequence"))).containsExactly(1L,2L,3L);assertThat(feed.status().get("reasons")).isEqualTo(Map.of("DUPLICATE",1L,"OLDER_TIME",1L));}
 @Test void sameSecondExecutionsAreNotPriceSizeDuplicates(){assertThat(feed.accept(trade(clock.now,1000,5),clock.now)).isTrue();assertThat(feed.accept(trade(clock.now,1005,5),clock.now)).isTrue();assertThat(feed.accept(trade(clock.now,1005,5),clock.now)).isFalse();assertThat(feed.minuteBars().get(0).volume()).isEqualTo(10);}
 @Test void missingVolumeNeverAllocated(){feed.accept(trade(clock.now,1000,5),clock.now);feed.accept(trade(clock.now+1000,5000,3),clock.now+1000);assertThat(feed.minuteBars().get(0).volume()).isEqualTo(8);assertThat(feed.snapshot().continuity()).isEqualTo("OBSERVED_PARTIAL");}
 @Test void cumulativeDecreaseAndEqualAreNotInvented(){feed.accept(trade(clock.now,1000,5),clock.now);assertThat(feed.accept(trade(clock.now+1,999,5),clock.now+1)).isFalse();assertThat(feed.accept(trade(clock.now+1,1000,5),clock.now+1)).isFalse();assertThat(feed.minuteBars().get(0).volume()).isEqualTo(5);}
 @Test void tradingDateResetAllowed(){feed.accept(trade(clock.now,1000,5),clock.now);clock.now+=86400000;assertThat(feed.accept(trade(clock.now,5,5),clock.now)).isTrue();assertThat(feed.minuteBars()).hasSize(2);}
 @Test void generationRejectsOldCallbackAndKeepsDisplayOnly(){quotes();String prior=feed.generation();feed.connection("RECONNECTING");assertThat(candidate().reason()).isEqualTo(KisPriceContract.Reason.DISCONNECTED);assertThat(feed.valuation(CODE).price()).isEqualTo(100);connect();assertThat(candidate().reason()).isEqualTo(KisPriceContract.Reason.GENERATION);assertThat(feed.accept(book(clock.now,102,5),clock.now,prior)).isFalse();quotes();assertThat(candidate().usable()).isTrue();assertThat(feed.minuteBars().get(0).volume()).isEqualTo(5);}
 @Test void oldAcknowledgementCannotAuthorizeNewGeneration(){String old=feed.generation();feed.connection("CONNECTED");feed.acknowledged("H0STCNT0",old);feed.acknowledged("H0STASP0",old);quotes();assertThat(candidate().reason()).isEqualTo(KisPriceContract.Reason.UNACKNOWLEDGED);}
 @Test void independentChannelsAndSymbol(){quotes();var before=feed.snapshot();assertThat(feed.accept(new KisFrameParser.Event("000660",clock.now,100,0,0,2000,"OPEN",null,5),clock.now)).isFalse();assertThat(feed.snapshot()).isEqualTo(before);feed.accept(book(clock.now,102,5),clock.now);assertThat(feed.snapshot().trade()).isEqualTo(before.trade());}
 @ParameterizedTest @EnumSource(KisPriceContract.Side.class) void sideUsesOppositeBestQuote(KisPriceContract.Side side){quotes();var c=feed.candidate(CODE,side);assertThat(c.usable()).isTrue();assertThat(c.price()).isEqualTo(side==KisPriceContract.Side.BUY?101:99);assertThat(c.source()).isEqualTo("KIS");assertThat(c.validUntil()).isEqualTo(clock.now+20000);}
 @ParameterizedTest @ValueSource(strings={"OFF","DISCONNECTED","UNACKNOWLEDGED","STALE","FUTURE","SOURCE","SYMBOL","HALTED","UNKNOWN_HALT","INVALID_BOOK","MISSING_SIDE"})
 void unsafeCandidateHasNoPrice(String reason){quotes();String code=CODE;
  switch(reason){case "OFF"->config.enabled=false;case "DISCONNECTED"->feed.connection("RECONNECTING");case "UNACKNOWLEDGED"->{feed.connection("CONNECTED");quotes();}case "STALE"->clock.now+=20001;case "FUTURE"->clock.now-=2001;case "SOURCE"->config.environment="VIRTUAL";case "SYMBOL"->code="000660";
   case "HALTED","UNKNOWN_HALT"->feed.accept(new KisFrameParser.Event(CODE,clock.now,100,0,0,1001,reason.equals("HALTED")?"HALTED":"UNKNOWN",null,1),clock.now);
   case "INVALID_BOOK"->feed.accept(book(clock.now,99,5),clock.now);case "MISSING_SIDE"->feed.accept(book(clock.now,0,5),clock.now);default->throw new AssertionError();}
  var c=feed.candidate(code,KisPriceContract.Side.BUY);assertThat(c.reason().name()).isEqualTo(reason);assertThat(c.price()).isNull();assertThat(c.validUntil()).isNull();
 }
 @Test void exactTwentySecondsAndTwoSecondTolerance(){quotes();clock.now+=20000;assertThat(candidate().usable()).isTrue();clock.now++;assertThat(candidate().reason()).isEqualTo(KisPriceContract.Reason.STALE);}
 @Test void unknownCalendarCannotAuthorize(){feed=new KisFeed(messages,config,new KrxSessionPolicy(),clock);connect();quotes();assertThat(candidate().reason()).isEqualTo(KisPriceContract.Reason.UNKNOWN_DAY);}
 @Test void missingDataAndProcessRestart(){feed=new KisFeed(messages,config);assertThat(candidate().reason()).isEqualTo(KisPriceContract.Reason.DISCONNECTED);connect();assertThat(candidate().reason()).isEqualTo(KisPriceContract.Reason.NO_DATA);assertThat(feed.valuation(CODE).price()).isNull();}
 @Test void immutableBookSnapshot(){quotes();assertThatThrownBy(()->feed.snapshot().book().levels().put("askLevels",List.of())).isInstanceOf(UnsupportedOperationException.class);}
 @Test void expirationDoesNotNeedUiTimer(){quotes();clock.now+=30000;assertThat(feed.snapshot().bookFreshness()).isEqualTo("STALE");assertThat(candidate().usable()).isFalse();assertThat(feed.valuation(CODE).price()).isEqualTo(100);assertThat(feed.valuation(CODE).state()).isEqualTo("STALE");}
 @Test void snapshotReadsNeverPublishOrCallProvider(){quotes();clearInvocations(messages);for(int i=0;i<100;i++){feed.snapshot();candidate();feed.valuation(CODE);}verifyNoInteractions(messages);}
 @Test void publicationFailureInvalidatesExecution(){quotes();doThrow(new IllegalStateException("synthetic")).when(messages).convertAndSend(anyString(),any(Object.class));assertThat(feed.accept(book(clock.now,102,3),clock.now)).isFalse();assertThat(candidate().reason()).isEqualTo(KisPriceContract.Reason.DISCONNECTED);}
 static Stream<Arguments> sessions(){return Stream.of(Arguments.of("08:00","PRE_OPEN"),Arguments.of("08:30","OPENING_AUCTION"),Arguments.of("09:00","CONTINUOUS"),Arguments.of("15:19:59","CONTINUOUS"),Arguments.of("15:20","CLOSING_AUCTION"),Arguments.of("15:30","CLOSED"));}
 @ParameterizedTest @MethodSource("sessions") void reviewedSessions(String time,String expected){var p=new KrxSessionPolicy(Map.of(LocalDate.of(2026,11,25),KrxSessionPolicy.Day.regular()));long n=LocalDate.of(2026,11,25).atTime(LocalTime.parse(time)).atZone(KisBars.SEOUL).toInstant().toEpochMilli();assertThat(p.at(n).name()).isEqualTo(expected);}
 @Test void weekendNotAssumedTradingDay(){clock.now=Instant.parse("2026-11-28T01:00:00Z").toEpochMilli();assertThat(new KrxSessionPolicy().at(clock.now)).isEqualTo(KrxSessionPolicy.Session.UNKNOWN_DAY);}
 @Test void explicitHolidayAndSpecialOpening(){var date=LocalDate.of(2026,11,25);assertThat(new KrxSessionPolicy(Map.of(date,KrxSessionPolicy.Day.holiday())).at(clock.now)).isEqualTo(KrxSessionPolicy.Session.HOLIDAY);var special=new KrxSessionPolicy.Day(true,LocalTime.of(9,30),LocalTime.of(10,30),LocalTime.of(16,20),LocalTime.of(16,30));assertThat(new KrxSessionPolicy(Map.of(date,special)).at(clock.now)).isEqualTo(KrxSessionPolicy.Session.OPENING_AUCTION);}
 @Test void closedValuationIsNotExecution(){quotes();clock.now=Instant.parse("2026-11-25T06:31:00Z").toEpochMilli();feed.accept(trade(clock.now,2000,5),clock.now);feed.accept(book(clock.now,101,5),clock.now);assertThat(candidate().reason()).isEqualTo(KisPriceContract.Reason.MARKET_CLOSED);assertThat(feed.valuation(CODE).state()).isEqualTo("CLOSED");}
 @Test void concurrentBookPublicationMatchesStateVersion()throws Exception{var workers=Executors.newFixedThreadPool(8);try{List<Callable<Boolean>> work=IntStream.range(0,800).mapToObj(i->(Callable<Boolean>)()->feed.accept(book(clock.now,101+i,10+i),clock.now)).toList();for(var r:workers.invokeAll(work))assertThat(r.get()).isTrue();assertThat(published).hasSize(800);long last=0;for(var p:published){long seq=((Number)p.get("sequence")).longValue();assertThat(seq).isGreaterThan(last);last=seq;}assertThat(feed.snapshot().book().sequence()).isEqualTo(last);assertThat(feed.snapshot().book().levels().get("askLevels")).isEqualTo(published.get(799).get("askLevels"));}finally{workers.shutdownNow();}}
 @Test void slowPublicationIsBoundedAndDoesNotBlockStateReads()throws Exception{
  var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
  doAnswer(i->{entered.countDown();release.await(5,TimeUnit.SECONDS);return null;}).when(messages).convertAndSend(anyString(),any(Object.class));
  feed=new KisFeed(messages,config,new KrxSessionPolicy(),clock,true);connect();
  try{feed.accept(book(clock.now,101,1),clock.now);assertThat(entered.await(2,TimeUnit.SECONDS)).isTrue();
   for(int i=0;i<256;i++)assertThat(feed.accept(book(clock.now,102+i,1),clock.now)).isTrue();
   assertThat(feed.publicationQueueSize()).isEqualTo(256);
   assertThat(feed.accept(book(clock.now,1000,1),clock.now)).isFalse();
   assertThat(feed.publicationQueueSize()).isZero();assertThat(candidate().reason()).isEqualTo(KisPriceContract.Reason.DISCONNECTED);
   assertThat(feed.snapshot().connection()).isEqualTo("PUBLICATION_OVERFLOW");
  }finally{release.countDown();feed.shutdownPublisher();}
 }
 @Test void haltWithoutVolumeIncreaseStillBlocksPrice(){quotes();assertThat(feed.accept(new KisFrameParser.Event(CODE,clock.now,100,0,0,1000,"HALTED",null,5),clock.now)).isFalse();assertThat(candidate().reason()).isEqualTo(KisPriceContract.Reason.HALTED);}
 @Test void unsubscribeRevokesCandidateImmediately(){quotes();feed.unacknowledged("H0STASP0");assertThat(candidate().reason()).isEqualTo(KisPriceContract.Reason.UNACKNOWLEDGED);}
 @Test void frameRecordOrderIsRetained(){String[] f=new String[46];Arrays.fill(f,"0");f[0]=CODE;f[1]="100000";f[2]="100";f[3]="3";f[12]="5";f[13]="1000";f[33]="20261125";f[35]="N";String first=String.join("^",f);f[13]="1005";var parsed=new KisFrameParser().parse("0|H0STCNT0|2|"+first+"^"+String.join("^",f),clock.now);feed.acceptFrame(parsed,clock.now,feed.generation());assertThat(published.stream().map(p->p.get("cumulativeVolume"))).containsExactly(1000L,1005L);assertThat(feed.minuteBars().get(0).volume()).isEqualTo(10);}
 @Test void changedIndividualVolumeWithSameCumulativeIsUncertainNotDuplicate(){feed.accept(trade(clock.now,1000,5),clock.now);assertThat(feed.accept(trade(clock.now,1000,3),clock.now)).isFalse();assertThat(feed.status().get("reasons")).isEqualTo(Map.of("CUMULATIVE_UNCERTAIN",1L));}
 @Test void invertedDepthIsNotABookSnapshot(){var levels=new HashMap<>(levels(101,99,10));var asks=new ArrayList<Map<String,Long>>();for(int i=0;i<10;i++)asks.add(Map.of("price",101L+i,"quantity",10L));asks.set(2,Map.of("price",90L,"quantity",10L));levels.put("askLevels",asks);assertThat(feed.accept(new KisFrameParser.Event(CODE,clock.now,0,0,0,0,"UNKNOWN",levels,0),clock.now)).isFalse();assertThat(feed.snapshot().book()).isNull();}
}
