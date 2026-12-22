package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lee.AllInOneStocks.service.KisAuthService;
import com.lee.AllInOneStocks.service.KisWebSocketService;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ContinuitySocketTest {
    @TempDir Path control;
    @Test void finalObservationReconnectsOnlyForTheAcknowledgedGeneration() throws Exception {
        exercise(true,true);
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void financialSocketSeparatesStatusFramesAndIndividualReleaseAcknowledgements(boolean acknowledge) throws Exception {
        exercise(acknowledge,false);
    }
    @Test void continuousSocketSleepsOutsideMarketAndReacquiresAfterFailure() throws Exception {
        var cfg=new KisReadOnlyConfig();cfg.continuousPaper=cfg.dayOperation=cfg.quoteContinuity=true;
        cfg.multiExecution=cfg.multiSymbol=cfg.enabled=cfg.websocket=cfg.plaintext=true;
        cfg.key=cfg.secret="fixture";cfg.reviewSymbols="005930,000660";
        var feed=new KisFeed(null,cfg);var transport=mock(KisTransport.class);
        var auth=mock(KisAuthService.class);when(auth.getApprovalKey()).thenReturn("fixture");
        var finance=mock(FinancialFeeds.class);
        when(finance.lanes()).thenReturn(Map.of("005930",mock(KisFeed.class),"000660",mock(KisFeed.class)));
        when(finance.observesRestrictions(anyString())).thenReturn(true);
        var market=new MarketSubscriptions();market.attachFinancialFeeds(finance);
        var peer=new AtomicReference<TextWebSocketHandler>();var opens=new AtomicInteger();
        var socket=mock(WebSocketSession.class);when(socket.isOpen()).thenReturn(true);
        var mapper=new ObjectMapper();
        doAnswer(call->{
            var req=mapper.readTree(((TextMessage)call.getArgument(0)).getPayload());
            if(req.at("/header/tr_type").asText().equals("1"))peer.get().handleMessage(socket,new TextMessage(
                    mapper.writeValueAsString(Map.of("header",req.at("/body/input"),"body",Map.of("rt_cd","0","msg1","SUBSCRIBE SUCCESS","msg_cd","OPSP0000")))));
            return null;
        }).when(socket).sendMessage(any());
        var service=new KisWebSocketService(auth,transport,cfg,feed,mapper,(h,u)->{
            opens.incrementAndGet();peer.set(h);return CompletableFuture.completedFuture(socket);
        });
        ReflectionTestUtils.setField(service,"market",market);
        try {
            for(int i=0;i<8;i++)ReflectionTestUtils.invokeMethod(service,"tick");
            assertThat(opens.get()).isZero();verify(auth,never()).getApprovalKey();
            when(transport.streamActive()).thenReturn(true);
            ReflectionTestUtils.invokeMethod(service,"tick");
            var first=feed.generation();assertThat(market.acknowledgedSlots()).isEqualTo(6);
            var stale=peer.get();stale.handleTransportError(socket,new java.io.IOException("fixture"));
            assertThat(market.acknowledgedSlots()).isZero();
            ReflectionTestUtils.invokeMethod(service,"tick");assertThat(opens.get()).isOne();
            ReflectionTestUtils.setField(service,"nextAttempt",0L);
            ReflectionTestUtils.invokeMethod(service,"tick");
            assertThat(opens.get()).isEqualTo(2);assertThat(feed.generation()).isNotEqualTo(first);
            stale.afterConnectionClosed(socket,CloseStatus.NORMAL);
            assertThat(market.acknowledgedSlots()).isEqualTo(6);
            long seconds=Long.parseLong(System.getenv().getOrDefault("CONTINUOUS_SOAK_SECONDS","0"));
            assertThat(seconds).isBetween(0L,1800L);
            long until=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(seconds);
            long loops=0;int initialThreads=Thread.activeCount();
            while(System.nanoTime()<until){
                peer.get().handleMessage(socket,new TextMessage("{\"header\":{\"tr_id\":\"PINGPONG\"}}"));
                ReflectionTestUtils.invokeMethod(service,"tick");assertThat(market.acknowledgedSlots()).isEqualTo(6);
                assertThat(feed.publicationQueueSize()).isZero();Thread.sleep(120);loops++;
            }
            assertThat(opens.get()).isEqualTo(2);verify(transport,times(12)).spend("REGISTER");
            if(seconds>0)System.out.printf("Synthetic socket soak seconds=%d ticks=%d connections=%d slots=%d threads=%d/%d%n",
                    seconds,loops,opens.get(),market.acknowledgedSlots(),initialThreads,Thread.activeCount());
            when(transport.streamActive()).thenReturn(false);ReflectionTestUtils.invokeMethod(service,"tick");
            assertThat(market.acknowledgedSlots()).isZero();assertThat(opens.get()).isEqualTo(2);
            verify(transport,never()).stopSession();
        } finally{service.close();}
    }
    private void exercise(boolean acknowledge,boolean reconnect) throws Exception {
        var cfg=new KisReadOnlyConfig();
        cfg.enabled=cfg.websocket=cfg.plaintext=cfg.multiSymbol=cfg.multiExecution=cfg.quoteContinuity=true;
        cfg.budget=4;cfg.reviewSymbols="005930,000660";cfg.key=cfg.secret="fixture";
        if(reconnect){
            cfg.finalProfile=KisReadOnlyConfig.FinalProfile.FINAL_LIVE_A;cfg.dayOperation=true;
            cfg.multiMaxConnections=2;cfg.controlDir=control.toString();
        }
        var feed=new KisFeed(null,cfg);
        var auth=mock(KisAuthService.class);when(auth.getApprovalKey()).thenReturn("fixture");
        var transport=mock(KisTransport.class);when(transport.active()).thenReturn(true);
        when(transport.reconnectAllowed()).thenReturn(reconnect);
        var finance=mock(FinancialFeeds.class);
        when(finance.lanes()).thenReturn(Map.of("005930",mock(KisFeed.class),"000660",mock(KisFeed.class)));
        when(finance.observesRestrictions(anyString())).thenReturn(true);
        var market=new MarketSubscriptions();market.attachFinancialFeeds(finance);
        var mapper=new ObjectMapper();var handler=new AtomicReference<TextWebSocketHandler>();
        var socket=mock(WebSocketSession.class);when(socket.isOpen()).thenReturn(true);
        var connections=new AtomicInteger();var registrations=new AtomicInteger();var releases=new AtomicInteger();
        doAnswer(call->{
            var request=mapper.readTree(((TextMessage)call.getArgument(0)).getPayload());
            boolean register="1".equals(request.at("/header/tr_type").asText());
            (register?registrations:releases).incrementAndGet();
            if(register || acknowledge){
                var body=Map.of("rt_cd","0","msg_cd",register?"OPSP0000":"fixture","msg1",register?"SUBSCRIBE SUCCESS":"UNSUBSCRIBE SUCCESS");
                handler.get().handleMessage(socket,new TextMessage(mapper.writeValueAsString(Map.of("body",body,"header",request.at("/body/input")))));
            }
            return null;
        }).when(socket).sendMessage(any());
        var service=new KisWebSocketService(auth,transport,cfg,feed,mapper,(peer,uri)->{
            connections.incrementAndGet();handler.set(peer);return CompletableFuture.completedFuture(socket);
        });
        ReflectionTestUtils.setField(service,"market",market);
        try {
            ReflectionTestUtils.invokeMethod(service,"tick");
            assertThat(market.acknowledgedSlots()).isEqualTo(6);
            handler.get().handleMessage(socket,new TextMessage("0|H0STMKO0|001|005930^Y^0^0^0^0^0^0^0^0^K"));
            verify(finance).rawStatus(eq(feed.generation()),argThat(e->"005930".equals(e.symbol()) && "Y".equals(e.halt())),anyLong());
            verify(finance,never()).event(anyString(),anyString(),any(),anyLong());
            if(reconnect){
                var epoch=feed.generation();
                Files.writeString(control.resolve("reconnect-generation"),"different-generation");
                ReflectionTestUtils.invokeMethod(service,"tick");
                assertThat(connections.get()).isOne();assertThat(releases.get()).isZero();
                Files.writeString(control.resolve("reconnect-generation"),epoch);
                ReflectionTestUtils.invokeMethod(service,"tick");
                assertThat(releases.get()).isEqualTo(6);
                ReflectionTestUtils.setField(service,"nextAttempt",0L);
                ReflectionTestUtils.invokeMethod(service,"tick");
                assertThat(connections.get()).isEqualTo(2);
                assertThat(feed.generation()).isNotEqualTo(epoch);
                assertThat(market.acknowledgedSlots()).isEqualTo(6);
                assertThat(registrations.get()).isEqualTo(12);
            }
        } finally {service.close();}
        if(reconnect)assertThat(releases.get()).isEqualTo(12);
        var report=mapper.valueToTree(feed.status()).at("/telemetry/shutdown");
        assertThat(report.path("subscriptionAcks").asInt()).isEqualTo(6);
        assertThat(report.path("clientReturns").asInt()).isEqualTo(6);
        assertThat(report.path("providerAck").asText()).isEqualTo(acknowledge?"VERIFIED":"UNVERIFIED");
    }
}
