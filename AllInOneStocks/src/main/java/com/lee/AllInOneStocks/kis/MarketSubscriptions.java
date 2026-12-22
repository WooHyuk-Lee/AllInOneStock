package com.lee.AllInOneStocks.kis;

import com.lee.AllInOneStocks.global.websocket.KisFrameParser.Event;
import org.springframework.stereotype.Component;
import java.time.Instant;
import java.util.*;

/** Display-only state. Each channel holds one value, independent of the financial feed. */
@Component
public class MarketSubscriptions {
    public static final String TRADE = "H0STCNT0", BOOK = "H0STASP0";
    public static final String STATUS = "H0STMKO0";
    private static final List<String> CHANNELS = List.of(TRADE, BOOK);
    record Key(String code, String channel) {}
    public record Command(String code, String channel, String type) {}
    enum Phase { WAITING, SENT, ACK, LIVE, RELEASE_SENT }
    private static final class Slot {
        Phase phase = Phase.WAITING;
        Event latest;
        KisBars.Bar minute;
        long received, sequence, requested;
    }
    private final Map<String,String> consumers = new HashMap<>();
    private final Map<String,Long> releaseAt = new HashMap<>();
    private final Map<Key,Slot> slots = new LinkedHashMap<>();
    private String generation = "";
    private long rejected, accepted, registrations, releases;

    private FinancialFeeds finance;

    @org.springframework.beans.factory.annotation.Autowired
    void attachFinancialFeeds(FinancialFeeds feeds) {
        finance=feeds;
        for (String symbol : feeds.lanes().keySet()) join("financial:"+symbol,symbol);
    }

    public synchronized void join(String peer, String code) {
        if(finance!=null && finance.lanes().keySet().stream().anyMatch(finance::observesRestrictions)
                && !finance.observesRestrictions(code))throw new KisTransport.Failure("SYMBOL_BOUNDARY");
        if (code.equals(consumers.get(peer))) return;
        if (consumers.containsKey(peer) || consumers.size() >= 256) throw new KisTransport.Failure("CLIENT_LIMIT");
        int reserved = reservedCodes().size();
        if (!reservedCodes().contains(code) && reserved >= 4) throw new KisTransport.Failure("SUBSCRIPTION_LIMIT");
        consumers.put(peer,code); releaseAt.remove(code);
    }
    private Set<String> reservedCodes() {
        var codes = new HashSet<>(consumers.values());
        slots.keySet().forEach(k -> codes.add(k.code));
        return codes;
    }
    public synchronized void leave(String peer,long now) {
        String code=consumers.remove(peer);
        if (code!=null && !consumers.containsValue(code) && slots.containsKey(new Key(code,TRADE)))
            releaseAt.put(code,now+2000);
    }
    public synchronized boolean hasConsumers() { return !consumers.isEmpty(); }
    public synchronized void reset(String epoch) {
        if (finance!=null) finance.connection(epoch);
        generation=epoch; slots.clear(); releaseAt.clear();
    }
    public synchronized List<Command> commands(long now) {
        List<Command> result = new ArrayList<>();
        if (generation.isEmpty()) return result;
        for (String code:new TreeSet<>(consumers.values())) {
            for (String channel:finance!=null && finance.observesRestrictions(code)?List.of(TRADE,BOOK,STATUS):CHANNELS) {
                var key=new Key(code,channel);
                var slot=slots.computeIfAbsent(key,ignored->new Slot());
                if (slot.phase==Phase.WAITING) {
                    slot.phase=Phase.SENT; slot.requested=now; registrations++;
                    result.add(new Command(code,channel,"1"));
                }
            }
        }
        for (var item:slots.entrySet()) {
            var key=item.getKey(); var slot=item.getValue();
            if (releaseAt.getOrDefault(key.code,Long.MAX_VALUE)<=now && slot.phase!=Phase.RELEASE_SENT) {
                slot.phase=Phase.RELEASE_SENT; slot.latest=null; releases++;
                result.add(new Command(key.code,key.channel,"2"));
            }
        }
        return result;
    }
    public synchronized List<Command> closeCommands() {
        return slots.entrySet().stream().filter(entry->entry.getValue().phase!=Phase.RELEASE_SENT)
            .map(entry->new Command(entry.getKey().code,entry.getKey().channel,"2")).toList();
    }
    public synchronized boolean releasedAndIdle() {
        return consumers.isEmpty() && slots.values().stream().allMatch(s->s.phase==Phase.RELEASE_SENT);
    }
    public synchronized void status(String epoch,com.lee.AllInOneStocks.kis.KrxMarketEvidence.MarketEvent event,long received){
        if(!generation.equals(epoch))return;
        var slot=slots.get(new Key(event.symbol(),STATUS));
        if(slot==null||slot.phase!=Phase.ACK && slot.phase!=Phase.LIVE)throw new KisTransport.Failure("STATUS_CONTRACT");
        finance.rawStatus(epoch,event,received);slot.phase=Phase.LIVE;
    }
    public synchronized void invalidStatus(String epoch,long received){if(finance!=null)finance.invalidStatus(epoch,received);}
    public synchronized boolean ackExpired(long now){
        return slots.values().stream().anyMatch(s->s.phase==Phase.SENT && now-s.requested>10000);
    }
    public synchronized int acknowledgedSlots(){
        return (int)slots.values().stream().filter(s->s.phase==Phase.ACK || s.phase==Phase.LIVE).count();
    }
    public synchronized void releaseAck(String epoch,String code,String channel){
        var key=new Key(code,channel);var slot=slots.get(key);
        if(generation.equals(epoch)&&slot!=null && slot.phase==Phase.RELEASE_SENT)slots.remove(key);
    }
    public synchronized void ack(String epoch,String code,String channel,boolean success,String messageCode) {
        var slot=slots.get(new Key(code,channel));
        if (!generation.equals(epoch)||slot==null) return;
        if (!success) throw new KisTransport.Failure("SUBSCRIPTION_REJECTED");
        if (slot.phase==Phase.SENT && "OPSP0000".equals(messageCode)) {
            slot.phase=Phase.ACK;
            if (finance!=null) finance.acknowledged(epoch,code,channel);
        }
        // No verified release indicator. An unconfirmed slot is held until socket teardown.
    }
    public synchronized boolean accept(String epoch,String channel,Event e,long now) {
        if (finance!=null) finance.event(epoch,channel,e,now);
        var slot=slots.get(new Key(e.code(),channel));
        boolean trade=TRADE.equals(channel);
        if (slot==null || !generation.equals(epoch) || slot.phase!=Phase.ACK && slot.phase!=Phase.LIVE
            || trade!=(e.book()==null) || e.timestamp()>now+2000 || now-e.timestamp()>20000
            || !date(now).equals(date(e.timestamp())) || !consumers.containsValue(e.code())) { rejected++; return false; }
        var prior=slot.latest;
        if (prior!=null && (e.timestamp()<prior.timestamp() || e.equals(prior)
                || trade && e.volume()<=prior.volume() && date(e.timestamp()).equals(date(prior.timestamp())))) {
            rejected++; return false;
        }
        if (trade) {
            long bucket=e.timestamp()/60000*60000;
            var old=slot.minute!=null && slot.minute.time()==bucket ? slot.minute : null;
            try {
                long volume=Math.addExact(old==null?0L:old.volume(),e.tradeVolume());
                slot.minute=new KisBars.Bar(bucket,old==null?e.price():old.open(),old==null?e.price():Math.max(old.high(),e.price()),
                    old==null?e.price():Math.min(old.low(),e.price()),e.price(),volume,false);
            } catch (ArithmeticException | IllegalArgumentException invalid) { rejected++; return false; }
        }
        slot.latest=e; slot.received=now; slot.sequence++; slot.phase=Phase.LIVE; accepted++; return true;
    }
    private static java.time.LocalDate date(long millis) { return Instant.ofEpochMilli(millis).atZone(KisBars.SEOUL).toLocalDate(); }
    public synchronized Map<String,Object> view(String code,long now) {
        var out=new LinkedHashMap<String,Object>();
        out.put("code",code);out.put("generation",generation);out.put("venue","KRX");
        for (String channel:CHANNELS) {
            var slot=slots.get(new Key(code,channel));
            var data=new LinkedHashMap<String,Object>();
            String state=generation.isEmpty()?"DISCONNECTED":slot==null?"WAITING":slot.phase.name();
            if (slot!=null && slot.phase==Phase.SENT && now-slot.requested>10000) state="ACK_UNCONFIRMED";
            if (slot!=null && slot.phase==Phase.RELEASE_SENT) state="RELEASE_UNCONFIRMED";
            if (slot!=null && slot.latest!=null) {
                var e=slot.latest;
                if (now-slot.received>20000 || now-e.timestamp()>20000) state="STALE";
                data.put("sequence",slot.sequence);data.put("sourceTime",e.timestamp());data.put("receivedAt",slot.received);
                data.put("tradingDay",date(e.timestamp()).toString());
                if (channel.equals(TRADE)) {
                    var bar=new LinkedHashMap<>(slot.minute.json());
                    bar.put("volumeProvenance","OBSERVED_PARTIAL");bar.put("feedGeneration",generation);
                    bar.put("lastSourceTime",e.timestamp());bar.put("lastVolume",e.volume());data.put("minute",bar);
                    data.put("price",e.price());data.put("change",e.change());data.put("rate",e.rate());data.put("cumulativeVolume",e.volume());
                } else data.putAll(e.book());
            }
            data.put("state",state);out.put(channel.equals(TRADE)?"trade":"book",data);
        }
        return out;
    }
    synchronized Map<String,Long> counters() {
        return Map.of("peers",(long)consumers.size(),"slots",(long)slots.size(),"accepted",accepted,
            "rejected",rejected,"registrations",registrations,"releaseRequests",releases);
    }
}
