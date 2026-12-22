package com.lee.AllInOneStocks.insights;

import java.time.*;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import static com.lee.AllInOneStocks.insights.InsightModels.*;

/** Fixed provider slots, single flight, no trade DB/Redis dependency. Snapshot publication is atomic. */
public final class InsightCache {
    public record Snapshot(Map<String,List<Point>> data, Instant fetchedAt, Instant attemptedAt, Status status, String reason) {}
    private final Clock clock; private final Executor executor;
    private Map<String,List<Point>> data=Map.of();private Instant fetched,attempted,next=Instant.MIN,window=Instant.MIN;
    private boolean running;private int attempts,failures;
    public InsightCache(Clock clock,Executor executor){this.clock=clock;this.executor=executor;}
    public synchronized Snapshot get(boolean enabled,Supplier<Map<String,List<Point>>> loader) {
        Instant now=clock.instant();
        if(!enabled)return new Snapshot(Map.of(),null,null,Status.NOT_CONFIGURED,"외부 통계 조회 비활성 또는 인증 미설정");
        if(!now.isBefore(next)&&!running) {
            if(now.isAfter(window.plus(Duration.ofDays(1)))){window=now;attempts=0;}
            if(attempts>=4) {next=window.plus(Duration.ofDays(1));return snapshot("RATE_LIMITED");}
            running=true;attempted=now;attempts++;
            try {executor.execute(()->refresh(loader));} catch(RuntimeException e){running=false;next=now.plusSeconds(3600);return snapshot("CAPACITY_LIMIT");}
        }
        return snapshot(running?"REFRESHING":failures>0?lastFailure:"");
    }
    private String lastFailure="";
    private void refresh(Supplier<Map<String,List<Point>>> loader) {
        try {
            Map<String,List<Point>> loaded=loader.get();
            if(loaded.isEmpty()||loaded.values().stream().anyMatch(List::isEmpty))throw new InsightHttp.Failure("NO_DATA");
            synchronized(this){data=Map.copyOf(loaded);fetched=clock.instant();next=fetched.plus(Duration.ofHours(12));failures=0;lastFailure="";}
        } catch(Exception e) {
            synchronized(this){failures++;lastFailure=e instanceof InsightHttp.Failure f?f.reason:"INVALID_RESPONSE";
                next=clock.instant().plus(Duration.ofHours(Math.min(12,1L<<Math.min(failures-1,4)))) ;}
        } finally {synchronized(this){running=false;}}
    }
    private Snapshot snapshot(String reason) {
        boolean old=fetched==null||!clock.instant().isBefore(fetched.plus(Duration.ofHours(12)));
        return new Snapshot(data,fetched,attempted,data.isEmpty()?Status.UNAVAILABLE:old||failures>0?Status.STALE:Status.OK,reason);
    }
}
