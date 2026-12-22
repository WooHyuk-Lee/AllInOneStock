package com.lee.AllInOneStocks.global.websocket;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** KRX schemas from official domestic_stock_functions_ws.py; never logs provider payloads. */
public class KisFrameParser {
    public record TradeCodes(String operation, String halt, String hourClass, String termination,
                             String viReferencePrice, String marketClass) {}
    public record Event(String code,long timestamp,long price,long change,double rate,long volume,
                        String marketState,Map<String,Object> book,long tradeVolume, TradeCodes codes) {
        public Event(String code,long timestamp,long price,long change,double rate,long volume,String marketState,
                     Map<String,Object> book,long tradeVolume) {
            this(code,timestamp,price,change,rate,volume,marketState,book,tradeVolume,null);
        }
    }
    public List<com.lee.AllInOneStocks.kis.KrxMarketEvidence.MarketEvent> parseStatus(String raw) {
        String[] parts=raw.split("\\|",4);
        if(parts.length!=4||!"0".equals(parts[0])||!"H0STMKO0".equals(parts[1]))
            throw new IllegalArgumentException("Invalid status channel");
        int count=Integer.parseInt(parts[2]);
        String[] fields=parts[3].split("\\^",-1);
        if(count<1||count>100||fields.length!=11*count)throw new IllegalArgumentException("Invalid status frame");
        var events=new ArrayList<com.lee.AllInOneStocks.kis.KrxMarketEvidence.MarketEvent>(count);
        for(int row=0;row<count;row++)events.add(com.lee.AllInOneStocks.kis.KrxMarketEvidence.MarketEvent.decode(
            Arrays.copyOfRange(fields,row*11,row*11+11)));
        return events;
    }
    public List<Event> parse(String frame, long received) {
        String[] parts=frame.split("\\|",-1);
        if(parts.length!=4 || !parts[0].equals("0"))throw new IllegalArgumentException("Invalid frame");
        boolean trade=parts[1].equals("H0STCNT0");
        if(!trade && !parts[1].equals("H0STASP0"))throw new IllegalArgumentException("Unsupported TR");
        int count=Integer.parseInt(parts[2]);
        if(count<1 || count>100)throw new IllegalArgumentException("Invalid count");
        String[] fields=parts[3].split("\\^",-1);
        if(fields.length%count!=0)throw new IllegalArgumentException("Incomplete frame");
        int width=fields.length/count;
        if(trade ? width!=46 && width!=47 : width!=59 && width!=63)throw new IllegalArgumentException("Unknown schema");
        List<Event> result=new ArrayList<>();
        for(int row=0;row<count;row++) {
            String[] f=Arrays.copyOfRange(fields,row*width,(row+1)*width);
            if(!f[0].matches("[0-9]{6}"))throw new IllegalArgumentException("Invalid code");
            LocalTime time=LocalTime.parse(f[1],DateTimeFormatter.ofPattern("HHmmss").withResolverStyle(java.time.format.ResolverStyle.STRICT));
            LocalDate date=trade?LocalDate.parse(f[33],DateTimeFormatter.BASIC_ISO_DATE):Instant.ofEpochMilli(received).atZone(ZoneId.of("Asia/Seoul")).toLocalDate();
            long ts=date.atTime(time).atZone(ZoneId.of("Asia/Seoul")).toInstant().toEpochMilli();
            if(trade) {
                long price=Long.parseLong(f[2]), volume=Long.parseLong(f[13]),change=Long.parseLong(f[4]);
                double rate=Double.parseDouble(f[5]);
                if(price<=0 || volume<0 || Long.parseLong(f[12])<0 || !Double.isFinite(rate) || !f[3].matches("[1-5]"))throw new IllegalArgumentException("Invalid trade");
                result.add(new Event(f[0],ts,price,change,rate,volume,"N".equals(f[35])?"OPEN":"Y".equals(f[35])?"HALTED":"UNKNOWN",null,Long.parseLong(f[12]),
                        new TradeCodes(f[34],f[35],f[43],f[44],f[45],width==47?f[46]:null)));
            } else {
                List<Map<String,String>> asks=new ArrayList<>(),bids=new ArrayList<>();
                for(int i=0;i<10;i++) {
                    for(int j:new int[]{3+i,13+i,23+i,33+i}) if(Long.parseLong(f[j])<0)throw new IllegalArgumentException("Invalid book level");
                    asks.add(Map.of("price",f[3+i],"quantity",f[23+i]));
                    bids.add(Map.of("price",f[13+i],"quantity",f[33+i]));
                }
                result.add(new Event(f[0],ts,0,0,0,0,"UNKNOWN",Map.of("askLevels",asks,"bidLevels",bids),0));
            }
        }
        return result;
    }
}
