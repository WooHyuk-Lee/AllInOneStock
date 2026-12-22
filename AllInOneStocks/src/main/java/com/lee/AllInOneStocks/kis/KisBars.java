package com.lee.AllInOneStocks.kis;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
public final class KisBars {
 public static final ZoneId SEOUL=ZoneId.of("Asia/Seoul");
 public record Bar(long time,long open,long high,long low,long close,Long volume,boolean complete){
  public Bar{if(time<=0||open<=0||low<=0||close<=0||high<Math.max(open,close)||low>Math.min(open,close)||high<low||high>9007199254740991L||volume!=null&&(volume<0||volume>9007199254740991L))throw new IllegalArgumentException("Invalid OHLCV");}
  public Map<String,Object> json(){var m=new LinkedHashMap<String,Object>();m.put("time",time);m.put("open",open);m.put("high",high);m.put("low",low);m.put("close",close);m.put("volume",volume);m.put("complete",complete);m.put("firstSourceTime",time);m.put("lastSourceTime",time);m.put("lastVolume",0);m.put("provenance","RECORDED");m.put("volumeProvenance",volume==null?"UNAVAILABLE":"PROVIDER_INTERVAL");return m;}
 }
 public static long number(JsonNode n,String name){String s=n.path(name).asText();if(!s.matches("-?[0-9]+"))throw new IllegalArgumentException("Missing numeric field");return Long.parseLong(s);}
 public static long positive(JsonNode n,String name){long x=number(n,name);if(x<=0||x>9007199254740991L)throw new IllegalArgumentException("Invalid price");return x;}
 public static List<Bar> parse(JsonNode rows,boolean daily,LocalDate first,LocalDate last,long now){
  if(!rows.isArray()||rows.size()>(daily?100:30))throw new IllegalArgumentException("Invalid history count");
  TreeMap<Long,Bar> sorted=new TreeMap<>();LocalDate today=Instant.ofEpochMilli(now).atZone(SEOUL).toLocalDate();
  for(JsonNode n:rows){
   LocalDate date=LocalDate.parse(n.path("stck_bsop_date").asText(),DateTimeFormatter.BASIC_ISO_DATE);
   if(date.isBefore(first)||date.isAfter(last)||date.isAfter(today))throw new IllegalArgumentException("History date outside request");
   LocalTime time=daily?LocalTime.MIDNIGHT:LocalTime.parse(n.path("stck_cntg_hour").asText(),DateTimeFormatter.ofPattern("HHmmss").withResolverStyle(java.time.format.ResolverStyle.STRICT));
   if(!daily&&(time.isBefore(LocalTime.of(9,0))||time.isAfter(LocalTime.of(15,30))))continue;
   long ts=date.atTime(time.withSecond(0)).atZone(SEOUL).toInstant().toEpochMilli();
   if(!daily&&ts>now)throw new IllegalArgumentException("Future minute");
   boolean complete=daily?date.isBefore(today):ts+60000<=now;
   long volume=number(n,daily?"acml_vol":"cntg_vol");if(volume<0)throw new IllegalArgumentException("Invalid volume");
   Bar bar=new Bar(ts,positive(n,"stck_oprc"),positive(n,"stck_hgpr"),positive(n,"stck_lwpr"),positive(n,daily?"stck_clpr":"stck_prpr"),complete?volume:null,complete);
   Bar old=sorted.putIfAbsent(ts,bar);if(old!=null&&!old.equals(bar))throw new IllegalArgumentException("Conflicting history duplicate");
  }
  return List.copyOf(sorted.values());
 }
 public static Map<Integer,Double> sma(List<Bar> daily){var out=new LinkedHashMap<Integer,Double>();for(int p:new int[]{5,10,20,60,120})if(daily.size()>=p){double sum=0;for(Bar b:daily.subList(daily.size()-p,daily.size()))sum+=b.close()/(double)p;out.put(p,sum);}return out;}
 /** Clock windows alone cannot establish a trading day or a halt. Never declares OPEN. */
 public static String market(long now){var t=Instant.ofEpochMilli(now).atZone(SEOUL);if(t.getDayOfWeek().getValue()>5)return "WEEKEND";if(t.toLocalTime().isBefore(LocalTime.of(9,0)))return "PRE_OPEN";if(!t.toLocalTime().isBefore(LocalTime.of(15,30)))return "AFTER_CLOSE";return "TRADING_DAY_UNCONFIRMED";}
}
