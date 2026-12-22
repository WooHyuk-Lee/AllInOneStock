package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lee.AllInOneStocks.service.KisAuthService;
import com.lee.AllInOneStocks.service.KisWebSocketService;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.handler.WebSocketSessionDecorator;
import reactor.core.publisher.Mono;
import reactor.netty.Connection;
import reactor.netty.http.server.HttpServer;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;

/** Executed outside the packaged JAR, in a container with loopback as its only interface. */
public class KisWsShutdownProbe {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> CHANNELS = Set.of("H0STCNT0", "H0STASP0", "H0STMKO0");

    private static void check(boolean condition, String test) {
        if (!condition) throw new AssertionError(test);
    }
    private static void until(BooleanSupplier condition, String test) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (!condition.getAsBoolean() && System.nanoTime() < end) Thread.sleep(10);
        check(condition.getAsBoolean(),test);
    }
    private static final class AdjustableClock extends Clock {
        volatile Instant now = Instant.now();
        public Instant instant(){return now;}
        public ZoneId getZone(){return ZoneOffset.UTC;}
        public Clock withZone(ZoneId zone){return Clock.fixed(now,zone);}
    }

    private static void scenario(String mode) throws Exception {
        var dir = Files.createTempDirectory("ws-gate");
        var clock = new AdjustableClock();
        var config = new KisReadOnlyConfig();
        config.enabled = config.websocket = config.plaintext = config.gateA = config.gateB = true;
        config.key = config.secret = "synthetic";
        config.controlDir = dir.toString();
        config.gateDate = LocalDate.now(KisBars.SEOUL).toString();
        var id = UUID.randomUUID();
        var account = UUID.randomUUID();
        var marker = dir.resolve("stop-"+id);
        var gate = new PaperGateB(clock,dir);
        // Only seed session identity here. The MySQL probe tests admission and one-use enrollment.
        var field = PaperGateB.class.getDeclaredField("permit");
        field.setAccessible(true);
        field.set(gate,new PaperGateB.Permit(id,LocalDate.parse(config.gateDate),clock.now.minusSeconds(2),
                clock.now.plusSeconds(120),"REAL","KRX",config.symbol,"QUOTE_SIMULATION",
                "synthetic","synthetic","synthetic","synthetic",account,"LOCAL_DERIVED_FILLS","synthetic",1));
        var transport = new KisTransport(config,JSON,gate);
        var authCalls = new AtomicInteger();
        var auth = new KisAuthService(transport,config){
            @Override public String getApprovalKey(){authCalls.incrementAndGet();return "fixture";}
        };
        var feed = new KisFeed(null,config);
        var subscribed = new CopyOnWriteArrayList<String>();
        var removed = new CopyOnWriteArrayList<String>();
        var peer = new AtomicReference<Connection>();
        var lateSent = new CountDownLatch(1);
        var delayedResponse = new CountDownLatch(1);
        var disconnected = new CountDownLatch(1);
        var server = HttpServer.create().host("127.0.0.1").port(0).route(routes -> routes.ws("/feed",(in,out)-> {
            in.withConnection(c->{peer.set(c);c.onDispose(disconnected::countDown);});
            return out.sendString(in.receive().asString().concatMap(raw->{
                try{
                    JsonNode frame=JSON.readTree(raw);
                    String type=frame.at("/header/tr_type").asText();
                    String channel=frame.at("/body/input/tr_id").asText();
                    check(CHANNELS.contains(channel) && config.symbol.equals(frame.at("/body/input/tr_key").asText()),"frame scope");
                    if(type.equals("1")){
                        subscribed.add(channel);
                        return Mono.just(JSON.writeValueAsString(Map.of("header",Map.of("tr_id",channel,"tr_key",config.symbol),
                                "body",Map.of("rt_cd","0"))));
                    }
                    check(type.equals("2"),"unsubscribe format");
                    removed.add(channel);
                    if(mode.equals("peer-delay") && removed.size()==3){
                        delayedResponse.countDown();
                        return Mono.delay(Duration.ofSeconds(9)).map(i->"synthetic delayed response");
                    }
                    if(mode.equals("late") && removed.size()==1){
                        lateSent.countDown();
                        return Mono.just("0|H0STCNT0|001|synthetic");
                    }
                    return Mono.empty(); // A provider unsubscribe acknowledgement is deliberately absent.
                }catch(Exception e){return Mono.error(e);}
            })).then();
        })).bindNow();
        var handler = new AtomicReference<TextWebSocketHandler>();
        var rawSocket = new AtomicReference<WebSocketSession>();
        var client = new StandardWebSocketClient();
        var ws = new KisWebSocketService(auth,transport,config,feed,JSON,(h,ignored)->{
            handler.set(h);
            return client.execute(h,new WebSocketHttpHeaders(),URI.create("ws://127.0.0.1:"+server.port()+"/feed"))
                .thenApply(s->{
                    rawSocket.set(s);
                    return new WebSocketSessionDecorator(s){
                        @Override public void sendMessage(WebSocketMessage<?> message)throws IOException {
                            var n=JSON.readTree(message.getPayload().toString());
                            if("2".equals(n.at("/header/tr_type").asText())){
                                if("H0STASP0".equals(n.at("/body/input/tr_id").asText())){
                                    if(mode.equals("partial"))throw new IOException("controlled write failure");
                                    if(mode.equals("delay"))try{Thread.sleep(5000);}catch(InterruptedException e){throw new IOException(e);}
                                }
                            }
                            super.sendMessage(message);
                            if(mode.equals("late") && "2".equals(n.at("/header/tr_type").asText()))
                                try{lateSent.await(400,TimeUnit.MILLISECONDS);Thread.sleep(60);}catch(InterruptedException e){throw new IOException(e);}
                        }
                    };
                });
        });
        try{
            ws.connect();
            until(()->feed.snapshot().subscriptions().size()==3,"three subscription acknowledgements");
            check(subscribed.size()==3 && CHANNELS.equals(Set.copyOf(subscribed)),"registered channels");
            if(mode.equals("peer-gone")){
                peer.get().dispose();
                until(()->!transport.active(),"revoked on disconnect");
            }
            long start=System.nanoTime();
            if(mode.equals("marker")) Files.createFile(marker);
            else if(mode.equals("expiry")) clock.now=clock.now.plusSeconds(121);
            if(mode.equals("marker") || mode.equals("expiry")){
                check(!gate.allowsAccount(account.toString()),"immediate denial");
                until(()->"STOPPED".equals(feed.status().get("connection")),"scheduler shutdown");
            }else ws.close();
            check(System.nanoTime()-start<TimeUnit.SECONDS.toNanos(5),"bounded shutdown");
            check(disconnected.await(3,TimeUnit.SECONDS),"peer disconnected");
            ws.close();
            check(!gate.allowsAccount(account.toString()) && !transport.active(),"grant and transport closed");
            var telemetry=JSON.valueToTree(feed.status()).at("/telemetry");
            var report=telemetry.path("shutdown");
            int expected=switch(mode){case "partial"->2;case "delay"->1;case "peer-gone"->0;default->3;};
            if(mode.equals("peer-delay"))check(delayedResponse.getCount()==0,"peer delayed its response");
            check(removed.size()==expected && Set.copyOf(removed).size()==expected,"wire unsubscribe count");
            check(expected==report.path("clientReturns").intValue() && expected==telemetry.path("unsubscribeSent").intValue(),"client returns");
            if(!mode.equals("peer-gone")){
                check(report.path("targets").intValue()==3 && report.path("subscriptionAcks").intValue()==3,"target snapshot");
                check(report.path("attempts").intValue()==(mode.equals("delay")?2:3),"attempt count");
                check(report.path("socketClose").asText().equals("RETURNED"),"socket close");
            }
            check(report.path("sendFailures").intValue()==(mode.equals("partial")?1:0),"send failure count");
            check(report.path("incomplete").intValue()==(mode.equals("delay")?1:0),"send timeout count");
            check("UNVERIFIED".equals(report.path("providerAck").asText()),"provider acknowledgement");
            handler.get().handleMessage(rawSocket.get(),new TextMessage("0|H0STCNT0|001|synthetic"));
            ws.subscribeToStock(config.symbol);
            var finalStats=JSON.valueToTree(feed.status()).at("/telemetry");
            check(finalStats.at("/channels/trade/rawFrames").longValue()==0,"late callback");
            check(finalStats.path("connectionAttempts").asInt()==1 && authCalls.get()==1,"no new session");
            System.out.println("WS_CASE "+JSON.writeValueAsString(Map.of(
                    "case",mode,"peerSubscriptions",subscribed.size(),"peerUnsubscribes",removed.size(),
                    "peerDisconnected",true,"lateFramesAccepted",0,"shutdown",report)));
            System.out.println("WS_PASS "+mode);
        } finally {
            ws.close();gate.close();server.disposeNow();
            Files.deleteIfExists(marker);Files.delete(dir);
        }
    }
    public static void main(String[] args) throws Exception {
        for(String mode:List.of("normal","marker","expiry","partial","delay","peer-gone","late","peer-delay"))scenario(mode);
    }
}
