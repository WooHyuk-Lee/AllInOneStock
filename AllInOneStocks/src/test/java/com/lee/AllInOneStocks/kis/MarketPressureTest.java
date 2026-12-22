package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.lang.management.ManagementFactory;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.assertj.core.api.Assertions.*;

class MarketPressureTest {
    static MarketReads.Key key(int id,MarketReads.Kind kind) {
        return new MarketReads.Key("VIRTUAL","KOSDAQ",String.format("%06d",id),kind,LocalDate.of(2026,12,3));
    }
    @Test void boundedQueueReservesTwoSlotsForCurrentQuotes() throws Exception {
        var svc=new MarketReads(Duration.ofSeconds(8));
        var pool=Executors.newFixedThreadPool(10);
        var hold=new CountDownLatch(1);var started=new CountDownLatch(1);
        try {
            var tasks=new ArrayList<Future<?>>();
            for(int i=0;i<6;i++){int id=i;tasks.add(pool.submit(()->svc.get(key(id,MarketReads.Kind.DAILY),()->{
                started.countDown();try{hold.await(5,TimeUnit.SECONDS);}catch(InterruptedException e){throw new IllegalStateException(e);}
                return Map.of();})));}
            assertThat(started.await(2,TimeUnit.SECONDS)).isTrue();
            awaitPending(svc,6);
            assertThatThrownBy(()->svc.get(key(7,MarketReads.Kind.DAILY),Map::of)).hasMessage("QUEUE_FULL");
            for(int i=0;i<2;i++){int id=i;tasks.add(pool.submit(()->svc.get(key(id,MarketReads.Kind.SNAPSHOT),Map::of)));}
            awaitPending(svc,8);
            assertThatThrownBy(()->svc.get(key(8,MarketReads.Kind.SNAPSHOT),Map::of)).hasMessage("QUEUE_FULL");
            hold.countDown();for(var f:tasks)f.get(4,TimeUnit.SECONDS);
            assertThat(svc.counters().get("maxQueue")).isLessThanOrEqualTo(8);
        }finally{hold.countDown();svc.close();pool.shutdownNow();}
    }
    static void awaitPending(MarketReads reads,int count)throws InterruptedException{
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        while(reads.counters().get("pending")!=count && System.nanoTime()<until)Thread.sleep(1);
        assertThat(reads.counters().get("pending")).isEqualTo((long)count);
    }
    @Test void expiredQueueWorkDoesNotConsumeAnotherUpstreamSlot()throws Exception{
        var svc=new MarketReads(Duration.ofMillis(100));var pool=Executors.newFixedThreadPool(2);
        var entered=new CountDownLatch(1);var hold=new CountDownLatch(1);var calls=new AtomicInteger();
        try{
            var f=pool.submit(()->svc.get(key(0,MarketReads.Kind.SNAPSHOT),()->{
                entered.countDown();try{hold.await(3,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}
                return Map.of();}));
            entered.await(2,TimeUnit.SECONDS);
            assertThatThrownBy(()->svc.get(key(1,MarketReads.Kind.SNAPSHOT),()->{calls.incrementAndGet();return Map.of();})).hasMessage("READ_TIMEOUT");
            hold.countDown();assertThatThrownBy(f::get).hasCauseInstanceOf(KisTransport.Failure.class);
            awaitPending(svc,0);assertThat(calls).hasValue(0);assertThat(svc.counters().get("entries")).isZero();
        }finally{hold.countDown();svc.close();pool.shutdownNow();}
    }
    @Test void repeatedDisconnectsAndSlowReadersHoldOnlyLatestValues(){
        var hub=new MarketSubscriptions();long t=Instant.parse("2026-12-03T03:00:00Z").toEpochMilli();
        for(int epoch=0;epoch<120;epoch++){
            String generation="g"+epoch;
            hub.reset(generation);
            for(int i=0;i<128;i++)hub.join("s"+i,"000660");
            assertThat(hub.commands(t)).hasSize(2);
            hub.ack(generation,"000660",MarketSubscriptions.TRADE,true,"OPSP0000");
            for(int tick=0;tick<256;tick++){
                long at=t+tick*100;
                var event=new com.lee.AllInOneStocks.global.websocket.KisFrameParser.Event("000660",at,101,1,1,tick+1,"OPEN",null,1);
                assertThat(hub.accept(generation,MarketSubscriptions.TRADE,event,at)).isTrue();
            }
            // A browser that supplied no credit all interval receives only the latest value.
            assertThat(hub.view("000660",t+25500).toString()).contains("sequence=256");
            for(int i=0;i<128;i++)hub.leave("s"+i,t+26000);
            assertThat(hub.commands(t+29000)).hasSize(2);
            assertThat(hub.counters()).containsEntry("peers",0L).containsEntry("slots",2L);
            t+=30000;
        }
        hub.reset("");assertThat(hub.counters()).containsEntry("slots",0L).containsEntry("accepted",30720L);
    }
    @Test void compareLegacyAndSharedSnapshotUnderTheSameReaders()throws Exception{
        var mapper=new ObjectMapper();String code="005930";
        for(boolean multi:List.of(false,true)){
            var cfg=new KisReadOnlyConfig();cfg.enabled=true;cfg.key="fixture";cfg.secret="fixture";cfg.multiSymbol=multi;cfg.reviewSymbols=code;
            var wire=org.mockito.Mockito.mock(KisTransport.class);
            org.mockito.Mockito.when(wire.active()).thenReturn(true);org.mockito.Mockito.when(wire.displayActive()).thenReturn(true);
            var auth=org.mockito.Mockito.mock(com.lee.AllInOneStocks.service.KisAuthService.class);
            var legacyContender=new CountDownLatch(1);
            // The legacy reader holds its cache lock here, outside the transport monitor.
            org.mockito.Mockito.when(auth.getAccessToken()).thenAnswer(inv -> {
                if (!multi) assertThat(legacyContender.await(4,TimeUnit.SECONDS)).isTrue();
                return "fixture";
            });
            var price=mapper.createObjectNode();var p=price.putObject("output");
            for(String k:List.of("stck_prpr","stck_oprc","stck_hgpr","stck_lwpr","acml_vol","prdy_vrss","prdy_ctrt"))p.put(k,100);
            var book=mapper.createObjectNode();var b=book.putObject("output1");
            for(int i=1;i<=10;i++)for(String k:List.of("askp","bidp","askp_rsqn","bidp_rsqn"))b.put(k+i,100);
            var calls=new AtomicInteger();
            org.mockito.Mockito.when(wire.call(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyMap(),
                org.mockito.ArgumentMatchers.anyMap(),org.mockito.ArgumentMatchers.eq("fixture"))).thenAnswer(inv->{
                calls.incrementAndGet();
                return inv.getArgument(0)==KisTransport.Operation.PRICE?price:book;
            });
            var provider=new KisReadOnlyProvider(wire,auth,cfg);var pool=Executors.newFixedThreadPool(32);
            var barrier=new CyclicBarrier(32);var jobs=new ArrayList<Future<Boolean>>();
            try{
                for(int i=0;i<32;i++)jobs.add(pool.submit(()->{barrier.await(5,TimeUnit.SECONDS);
                    try{if(multi)provider.detail(code,"KOSPI","snapshot");else provider.snapshot(code);return true;}
                    catch(KisTransport.Failure e){if(!"REQUEST_IN_PROGRESS".equals(e.getMessage()))throw e;legacyContender.countDown();return false;}}));
                int accepted=0;for(var job:jobs)if(job.get(5,TimeUnit.SECONDS))accepted++;
                assertThat(calls).hasValue(2);if(multi)assertThat(accepted).isEqualTo(32);else assertThat(accepted).isLessThan(32);
                System.out.println("SNAPSHOT_COMPARISON "+mapper.writeValueAsString(Map.of("multi",multi,"readers",32,
                    "accepted",accepted,"busy",32-accepted,"upstream",calls.get())));
            }finally{provider.closeReads();pool.shutdownNow();}
        }
    }
    @Test void concentratedAndDistributedLoad()throws Exception{
        var os=ManagementFactory.getPlatformMXBean(com.sun.management.OperatingSystemMXBean.class);
        for(int symbols:List.of(1,4)){
            var svc=new MarketReads();var pool=Executors.newFixedThreadPool(32);var go=new CountDownLatch(1);
            var upstream=new AtomicInteger();var tasks=new ArrayList<Future<Long>>();long cpu=os.getProcessCpuTime();
            try{
                for(int i=0;i<128;i++){int id=i%symbols;tasks.add(pool.submit(()->{
                    go.await();long start=System.nanoTime();svc.get(key(id,MarketReads.Kind.SNAPSHOT),()->{
                        upstream.incrementAndGet();try{Thread.sleep(12);}catch(InterruptedException e){Thread.currentThread().interrupt();}
                        return Map.of("id",id);});return (System.nanoTime()-start)/1000;
                }));}
                go.countDown();var lat=new ArrayList<Long>();
                for(var f:tasks)lat.add(f.get(5,TimeUnit.SECONDS));Collections.sort(lat);
                assertThat(upstream).hasValue(symbols);
                var result=new LinkedHashMap<String,Object>();result.put("clients",128);result.put("workers",32);
                result.put("symbols",symbols);result.put("loads",upstream.get());result.put("counters",svc.counters());
                result.put("p50us",lat.get(63));result.put("p95us",lat.get(121));result.put("p99us",lat.get(126));
                result.put("cpuNanos",os.getProcessCpuTime()-cpu);
                result.put("heapBytes",ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
                System.out.println("CATALOG_LOAD "+new ObjectMapper().writeValueAsString(result));
            }finally{svc.close();pool.shutdownNow();}
        }
    }
}
