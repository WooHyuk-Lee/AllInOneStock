package com.lee.AllInOneStocks.service;
import com.lee.AllInOneStocks.global.common.OrderRejectedException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.*;

@Service @RequiredArgsConstructor
public class MarketDataService {
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final SimpMessagingTemplate messaging;
    @Value("${market.mode:LIVE}") private String mode;
    @Value("${market.max-age-ms:20000}") private long maxAge;
    @Value("${market.future-tolerance-ms:2000}") private long futureTolerance;
    @Value("${market.live.orders-enabled:false}") private boolean liveOrders;
    private final java.util.concurrent.atomic.AtomicLong rejected = new java.util.concurrent.atomic.AtomicLong();
    public void rejected() { rejected.incrementAndGet(); }
    private volatile boolean connected;
    private volatile String generation = UUID.randomUUID().toString();
    private volatile String state = "DISCONNECTED";
    private static final DefaultRedisScript<Long> STORE = new DefaultRedisScript<>("""
        local old = redis.call('GET', KEYS[1])
        local n = cjson.decode(ARGV[1])
        if old then
          local o = cjson.decode(old)
          if n.sourceTime < o.sourceTime or
            (n.sourceTime == o.sourceTime and n.volume <= o.volume) then return 0 end
        end
        redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[2]); return 1
        """, Long.class);
    @PostConstruct void validateConfig() {
        if (!Set.of("LIVE", "DEMO").contains(mode) || maxAge < 100 || maxAge > 30000
                || futureTolerance < 0 || futureTolerance > 5000) throw new IllegalArgumentException("Invalid market configuration");
    }
    public String mode() { return mode; }
    public String feedGeneration() { return generation; }
    public synchronized void connection(boolean up, String reason) {
        if (up && !connected) generation = UUID.randomUUID().toString();
        connected = up; state = reason;
    }
    public Map<String,Object> status() { return Map.of("mode",mode,"connection",state,"connected",connected,
            "maxAgeMs",maxAge,"liveOrdersEnabled",liveOrders,"rejectedMessages",rejected.get()); }
    public String key(String code) { return "MARKET:" + mode + ":QUOTE:" + code; }
    public boolean accept(String source, String code, long price, long timestamp, long received,
                          long volume, long change, double rate, String marketState) {
        MarketQuote q = new MarketQuote(code,price,Instant.ofEpochMilli(timestamp).atZone(ZoneId.of("Asia/Seoul")).toLocalTime().toString(),
                change,rate,volume,source,timestamp,received,received,true,state,marketState,generation);
        validate(q, code, System.currentTimeMillis(), false);
        try {
            Long saved = redis.execute(STORE,List.of(key(code)),mapper.writeValueAsString(q),"86400000");
            if (Long.valueOf(1).equals(saved)) { messaging.convertAndSend("/topic/stock/"+code,q); return true; }
            return false;
        } catch (Exception e) { throw new IllegalArgumentException("Quote unavailable"); }
    }
    public void validate(MarketQuote q, String code, long now, boolean forOrder) {
        if (q == null || !code.matches("[0-9A-Z]{6}") || !code.equals(q.code()) || q.price()<=0
                || !Double.isFinite(q.rate()) || q.volume()<0 || !mode.equals(q.source()) || !q.valid()
                || q.sourceTime()<=0 || q.receivedAt()<=0 || q.lastValidAt()!=q.receivedAt()
                || q.sourceTime()>now+futureTolerance || q.receivedAt()>now+futureTolerance
                || q.sourceTime()>q.receivedAt()+futureTolerance
                || now-q.sourceTime()>maxAge || now-q.receivedAt()>maxAge)
            throw new IllegalArgumentException("Invalid or stale quote");
        if (forOrder && (!connected || !generation.equals(q.generation()) || !"OPEN".equals(q.marketState())))
            throw new IllegalArgumentException("Market feed unavailable");
        if (forOrder && "LIVE".equals(mode)) {
            ZonedDateTime local=Instant.ofEpochMilli(now).atZone(ZoneId.of("Asia/Seoul"));
            if (!liveOrders || local.getDayOfWeek().getValue()>5 || local.toLocalTime().isBefore(LocalTime.of(9,0))
                    || !local.toLocalTime().isBefore(LocalTime.of(15,30))) throw new IllegalArgumentException("LIVE orders closed");
        }
    }
    public MarketQuote valuation(String code) {
        try {
            String raw=redis.opsForValue().get(key(code));
            MarketQuote q=raw==null?null:mapper.readValue(raw,MarketQuote.class);
            validate(q,code,System.currentTimeMillis(),false);
            if(!connected || !generation.equals(q.generation()) || !"OPEN".equals(q.marketState()))
                throw new IllegalArgumentException("Feed unavailable");
            return q;
        } catch(Exception e) { throw new IllegalArgumentException("Valuation unavailable"); }
    }
    public long price(String code) {
        try {
            String raw=redis.opsForValue().get(key(code));
            MarketQuote q=raw==null?null:mapper.readValue(raw,MarketQuote.class);
            validate(q,code,System.currentTimeMillis(),true); return q.price();
        } catch (JsonProcessingException | IllegalArgumentException invalidQuote) {
            throw new OrderRejectedException("Safe market price unavailable");
        }
    }
    public synchronized void book(String source,String code,long timestamp, Map<String,Object> book) {
        long now=System.currentTimeMillis();
        if (!mode.equals(source) || !code.matches("[0-9A-Z]{6}") || timestamp>now+futureTolerance || now-timestamp>maxAge)
            throw new IllegalArgumentException("Invalid book");
        Long previous=bookTimes.get(code);
        if(previous!=null && timestamp<=previous)return;
        bookTimes.put(code,timestamp);
        Map<String,Object> out=new HashMap<>(book);out.put("code",code);out.put("source",source);
        out.put("sourceTime",timestamp);out.put("receivedAt",now);
        messaging.convertAndSend("/topic/stock/orderbook/"+code,out);
    }
    private final Map<String,Long> bookTimes=new HashMap<>();
}
