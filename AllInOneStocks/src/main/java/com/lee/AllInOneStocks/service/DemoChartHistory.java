package com.lee.AllInOneStocks.service;

import org.springframework.stereotype.Service;
import java.util.*;
import java.time.*;

/** Chart-only bounded process memory. Never read by trading/valuation code. */
@Service
public class DemoChartHistory {
    public record Candle(long time, long open, long high, long low, long close,
                         long firstSourceTime, long lastSourceTime, long lastVolume, String provenance,
                         Long volume, String volumeProvenance, boolean complete) {}
    private final Map<String, NavigableMap<Long, Candle>> histories = new HashMap<>();
    private final Map<String, NavigableMap<Long, Candle>> daily = new HashMap<>();
    private static final int CAPACITY = 120;
    public static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    public static long day(long timestamp) {
        return Instant.ofEpochMilli(timestamp).atZone(SEOUL).toLocalDate().atStartOfDay(SEOUL).toInstant().toEpochMilli();
    }
    public static boolean virtualTradingDay(long timestamp) {
        return Instant.ofEpochMilli(timestamp).atZone(SEOUL).getDayOfWeek().getValue() <= 5;
    }
    /** Independent synthetic interval total, NOT the quote's process tick counter or exchange volume. */
    public static long simulatedVolume(String code, long bucket, long last) {
        return (Math.floorDiv(last - bucket, 1000) + 1) * (1 + Math.floorMod(Math.floorDiv(bucket, 60000) + (code.equals("D00002") ? 7 : 0), 19));
    }
    public static long price(String code, long index, String scenario) {
        long base = switch (code) { case "D00001" -> 100000; case "D00002" -> 50000;
            default -> throw new IllegalArgumentException("Unknown DEMO symbol"); };
        if (!Set.of("STEP", "STATIC").contains(scenario)) throw new IllegalArgumentException("Unknown scenario");
        return base + (scenario.equals("STATIC") ? 0 : Math.floorMod(index, 5) * 100);
    }
    public synchronized void record(String code, long timestamp, long index, long interval, String scenario) {
        if (timestamp <= 0 || index < 0 || interval < 100 || interval > 10000)
            throw new IllegalArgumentException("Invalid chart event");
        long current = price(code, index, scenario);
        NavigableMap<Long, Candle> bars = histories.computeIfAbsent(code, k -> new TreeMap<>());
        if (bars.isEmpty()) {
            // Only before first accepted quote: nominal fixed-delay reconstruction, NOT an exchange record.
            long start = Math.floorDiv(timestamp, 60000) * 60000 - (CAPACITY - 1L) * 60000;
            long steps = Math.floorDiv(timestamp - start, interval);
            for (long n = steps; n > 0; n--)
                add(bars, timestamp - n * interval, price(code, index - n, scenario), index - n + 1, "SIMULATED");
        }
        add(bars, timestamp, current, index + 1, "RECORDED");
        while (bars.size() > CAPACITY) bars.pollFirstEntry();
        var days = daily.computeIfAbsent(code, k -> new TreeMap<>());
        if (days.isEmpty()) {
            LocalDate date = Instant.ofEpochMilli(timestamp).atZone(SEOUL).toLocalDate();
            // Virtual weekdays only. No claim to be the KRX holiday calendar; no runtime gap filling.
            for (int n = 0; n < 239;) {
                date = date.minusDays(1);
                if (date.getDayOfWeek().getValue() > 5) continue;
                long t = date.atStartOfDay(SEOUL).toInstant().toEpochMilli(), end = t + 86400000 - 1;
                long open = price(code,date.toEpochDay(),scenario), close = price(code,date.toEpochDay()+2,scenario);
                long low = price(code,0,scenario), high = price(code,4,scenario);
                days.put(t,new Candle(t,open,high,low,close,t,end,0,"SIMULATED",
                        simulatedVolume(code,t,end),"SIMULATED",true)); n++;
            }
        }
        if (virtualTradingDay(timestamp)) addBucket(days, day(timestamp), timestamp, current, index+1, "RECORDED", code);
        while (days.size() > 240) days.pollFirstEntry();
    }
    private void add(NavigableMap<Long, Candle> bars, long t, long p, long volume, String provenance) {
        long minute = Math.floorDiv(t, 60000) * 60000;
        if (!bars.isEmpty() && minute < bars.lastKey()) return;
        Candle old = bars.get(minute);
        if (old != null && (t < old.lastSourceTime() || (t == old.lastSourceTime() && volume <= old.lastVolume()))) return;
        if (old == null) bars.put(minute, new Candle(minute,p,p,p,p,t,t,volume,provenance,null,"UNAVAILABLE",false));
        else bars.put(minute, new Candle(minute,old.open(),Math.max(old.high(),p),Math.min(old.low(),p),p,
                old.firstSourceTime(),t,volume,old.provenance().equals(provenance) ? provenance : "MIXED",null,"UNAVAILABLE",false));
    }
    private void addBucket(NavigableMap<Long,Candle> bars,long bucket,long t,long p,long counter,String provenance,String code) {
        if (!bars.isEmpty() && bucket < bars.lastKey()) return;
        Candle old=bars.get(bucket);
        if(old!=null && (t<old.lastSourceTime() || (t==old.lastSourceTime() && counter<=old.lastVolume())))return;
        bars.put(bucket,new Candle(bucket,old==null?p:old.open(),old==null?p:Math.max(old.high(),p),
                old==null?p:Math.min(old.low(),p),p,old==null?t:old.firstSourceTime(),t,counter,
                old==null?provenance:old.provenance().equals(provenance)?provenance:"MIXED",
                simulatedVolume(code,bucket,t),"SIMULATED",false));
    }
    public record MinuteWindow(long asOf, List<Candle> bars) {}

    public synchronized MinuteWindow minuteWindow(String code, int limit, Clock clock) {
        long now = clock.millis();
        long minute = Math.floorDiv(now, 60000) * 60000;
        return new MinuteWindow(now, snapshot(code, limit, minute - (CAPACITY - 1L) * 60000, minute, now));
    }

    public synchronized List<Candle> snapshot(String code, int limit) {
        return snapshot(code, limit, Long.MIN_VALUE, Long.MAX_VALUE, System.currentTimeMillis());
    }

    private List<Candle> snapshot(String code, int limit, long first, long last, long now) {
        if (limit < 1 || limit > CAPACITY) throw new IllegalArgumentException("Chart limit must be 1..120");
        var bars = histories.get(code);
        if (bars == null) return List.of();
        var result = bars.subMap(first, true, last, true).descendingMap().values().stream().limit(limit).toList();
        var ordered = new ArrayList<>(result); Collections.reverse(ordered);
        return ordered.stream().map(b->decorate(b,code,b.time()+60000<=now)).toList();
    }
    private Candle decorate(Candle b,String code,boolean complete) {
        return new Candle(b.time(),b.open(),b.high(),b.low(),b.close(),b.firstSourceTime(),b.lastSourceTime(),
                b.lastVolume(),b.provenance(),simulatedVolume(code,b.time(),b.lastSourceTime()),"SIMULATED",complete);
    }
    public synchronized List<Candle> dailySnapshot(String code,int limit,long now) {
        if(limit<1 || limit>240)throw new IllegalArgumentException("Daily limit must be 1..240");
        var days=daily.get(code);if(days==null)return List.of();
        long today=day(now), earliest=today-400L*86400000;
        var result=days.headMap(today,true).descendingMap().values().stream()
                .filter(b->b.time()>=earliest).limit(limit).toList();
        var ordered=new ArrayList<>(result);Collections.reverse(ordered);
        return ordered.stream().map(b->decorate(b,code,b.time()<day(now))).toList();
    }
}
