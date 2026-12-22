package com.lee.AllInOneStocks.service;
import com.lee.AllInOneStocks.domain.stock.Stock;
import com.lee.AllInOneStocks.domain.stock.repository.StockRepository;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.concurrent.*;

@Service @RequiredArgsConstructor
public class DemoMarketService {
 private final com.lee.AllInOneStocks.global.config.ServiceSurface surface;
 private final MarketDataService market;
 private final StockRepository stocks;
 private final JdbcTemplate jdbc;
 private final DemoChartHistory history;
 @Value("${market.demo.tick-ms:1000}") private long interval;
 private ScheduledExecutorService executor;
 @Value("${market.demo.scenario:STEP}") private String scenario;
 private long tick;
 @EventListener(ApplicationReadyEvent.class)
 public void start() {
  String actual=jdbc.queryForObject("SELECT DATABASE()",String.class);
  if(!market.mode().equals("DEMO")) {
   if(actual!=null && actual.endsWith("_demo"))throw new IllegalStateException("LIVE cannot use a DEMO database");
   return;
  }
  // Prevent accidental demo trading against an existing LIVE database.
  String database=jdbc.queryForObject("SELECT DATABASE()",String.class);
  if(database==null || !database.endsWith("_demo"))throw new IllegalStateException("DEMO requires a dedicated database ending in _demo");
  if (!surface.demo()) return;
  if(!Set.of("STEP","STATIC").contains(scenario))throw new IllegalArgumentException("Invalid scenario");
  if(interval<100 || interval>10000)throw new IllegalArgumentException("Invalid demo interval");
  for(String code:List.of("D00001","D00002")) if(!stocks.existsById(code))
   stocks.save(Stock.builder().code(code).name("DEMO "+code).market("DEMO").build());
  market.connection(true,"DEMO_RUNNING");
  executor=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"demo-quotes");t.setDaemon(true);return t;});
  executor.scheduleWithFixedDelay(this::publish,0,interval,TimeUnit.MILLISECONDS);
 }
 private void publish() {
  try {
   long now=System.currentTimeMillis(); long step=tick++%5; if(scenario.equals("STATIC"))step=0;
   for(String code:List.of("D00001","D00002")) {
    long price=DemoChartHistory.price(code,tick-1,scenario);
    if(market.accept("DEMO",code,price,now,now,tick,step*100,step/10.0,"OPEN")) {
     try { history.record(code,now,tick-1,interval,scenario); }
     catch(RuntimeException ignored) { /* Chart failure must not change accepted trading prices. */ }
    }
    market.book("DEMO",code,now,Map.of("askLevels",List.of(Map.of("price",""+(price+100),"quantity","100")),
       "bidLevels",List.of(Map.of("price",""+(price-100),"quantity","100"))));
   }
  }catch(Exception ignored){ /* Redis outage leaves quotes stale; no fabricated freshness. */ }
 }
 @PreDestroy public void stop(){if(executor!=null)executor.shutdownNow();}
}
