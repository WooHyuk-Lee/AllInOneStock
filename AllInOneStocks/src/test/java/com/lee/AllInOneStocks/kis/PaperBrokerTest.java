package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lee.AllInOneStocks.global.config.WebSocketConfig;
import com.lee.AllInOneStocks.global.websocket.KisFrameParser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.*;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.*;
import org.springframework.boot.autoconfigure.security.servlet.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.*;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import java.lang.reflect.Type;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

/** Real loopback STOMP sockets, synthetic feed only; no application DB or external providers. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,classes=PaperBrokerTest.App.class,properties={"kis.readonly.enabled=true","service.surface=DEMO"})
class PaperBrokerTest {
 @Configuration @EnableAutoConfiguration(exclude={DataSourceAutoConfiguration.class,HibernateJpaAutoConfiguration.class,RedisAutoConfiguration.class,RedisRepositoriesAutoConfiguration.class,SecurityAutoConfiguration.class,UserDetailsServiceAutoConfiguration.class})
 @Import({WebSocketConfig.class, com.lee.AllInOneStocks.global.config.ServiceSurface.class})
 static class App { @Bean KisReadOnlyConfig fixtureConfig(){var c=new KisReadOnlyConfig();c.enabled=true;return c;} @Bean KisFeed fixtureFeed(SimpMessagingTemplate messages,KisReadOnlyConfig c){return new KisFeed(messages,c,new KrxSessionPolicy());} }
 @LocalServerPort int port;@Autowired KisFeed feed;
 @Autowired org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler broker;
 @Test void twoSubscribersObserveOrderedBurstAndSymbolIsolation()throws Exception{
  feed.connection("CONNECTED");var clients=new ArrayList<WebSocketStompClient>();var sessions=new ArrayList<StompSession>();var received=new ArrayList<List<Long>>();var latches=new ArrayList<CountDownLatch>();var wrong=new java.util.concurrent.atomic.AtomicInteger();
  long start=System.nanoTime(),heapBefore=Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory();
  try{
   for(int i=0;i<2;i++){
    var client=new WebSocketStompClient(new StandardWebSocketClient());client.setMessageConverter(new org.springframework.messaging.converter.MappingJackson2MessageConverter());clients.add(client);
    var headers=new WebSocketHttpHeaders();headers.setOrigin("http://localhost:5173");var session=client.connectAsync("ws://127.0.0.1:"+port+"/ws-stomp/websocket",headers,new StompSessionHandlerAdapter(){}).get(10,TimeUnit.SECONDS);sessions.add(session);
    List<Long> seq=Collections.synchronizedList(new ArrayList<>());received.add(seq);var latch=new CountDownLatch(200);latches.add(latch);
    session.subscribe("/topic/kis/orderbook/005930",new StompFrameHandler(){public Type getPayloadType(StompHeaders h){return Map.class;}public void handleFrame(StompHeaders h,Object payload){var q=(Map<?,?>)payload;seq.add(((Number)q.get("sequence")).longValue());latch.countDown();}});
    session.subscribe("/topic/kis/orderbook/000660",new StompFrameHandler(){public Type getPayloadType(StompHeaders h){return Map.class;}public void handleFrame(StompHeaders h,Object p){wrong.incrementAndGet();}});
   }
   // Subscription processing barrier via broker registry, not a guessed network delay.
   var header=org.springframework.messaging.simp.SimpMessageHeaderAccessor.create(org.springframework.messaging.simp.SimpMessageType.MESSAGE);header.setDestination("/topic/kis/orderbook/005930");
   var probe=org.springframework.messaging.support.MessageBuilder.createMessage(new byte[0],header.getMessageHeaders());
   long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
   while(broker.getSubscriptionRegistry().findSubscriptions(probe).size()<2&&System.nanoTime()<deadline)Thread.sleep(10);
   assertThat(broker.getSubscriptionRegistry().findSubscriptions(probe)).hasSize(2);
   for(int i=0;i<200;i++){long now=System.currentTimeMillis();var asks=new ArrayList<Map<String,Long>>();var bids=new ArrayList<Map<String,Long>>();for(int j=0;j<10;j++){asks.add(Map.of("price",110L+j,"quantity",1L+i));bids.add(Map.of("price",100L-j,"quantity",1L+i));}assertThat(feed.accept(new KisFrameParser.Event("005930",now/1000*1000,0,0,0,0,"UNKNOWN",Map.of("askLevels",asks,"bidLevels",bids),0),now)).isTrue();}
   for(var latch:latches)assertThat(latch.await(15,TimeUnit.SECONDS)).as("Received=%s, feed=%s",received.stream().map(List::size).toList(),feed.status()).isTrue();
   assertThat(received.get(0)).hasSize(200).isSorted().doesNotHaveDuplicates();assertThat(received.get(1)).isEqualTo(received.get(0));assertThat(wrong.get()).isZero();assertThat(feed.publicationQueueSize()).isZero();
   long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start),heapAfter=Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory();
   System.out.println("PAPER_SYNTHETIC_STOMP input=200 subscribers=2 received=400 inversions=0 queueFinal=0 durationMs="+elapsed+" heapDeltaBytes="+(heapAfter-heapBefore));
  }finally{for(var s:sessions)if(s.isConnected())s.disconnect();for(var c:clients)c.stop();feed.connection("STOPPED");}
 }
}
