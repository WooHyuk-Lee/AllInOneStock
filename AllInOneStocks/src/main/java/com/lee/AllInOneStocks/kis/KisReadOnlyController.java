package com.lee.AllInOneStocks.kis;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import java.util.*;
@RestController
@RequestMapping("/api/market/kis")
public class KisReadOnlyController {
 private final KisReadOnlyProvider provider;private final KisFeed feed;
 public KisReadOnlyController(KisReadOnlyProvider p,KisFeed f){provider=p;feed=f;}
 @GetMapping("/status") public Map<String,Object> status(jakarta.servlet.http.HttpServletResponse response){response.setHeader("Cache-Control","no-store");var s=new LinkedHashMap<>(provider.status());s.put("websocket",feed.status());return s;}
 @GetMapping("/opening-day") public ResponseEntity<Map<String,Object>> openingDay(){return check(KisTransport.Operation.HOLIDAY);}
 @GetMapping("/vi-history") public ResponseEntity<Map<String,Object>> viHistory(){return check(KisTransport.Operation.VI_HISTORY);}
 private ResponseEntity<Map<String,Object>> check(KisTransport.Operation op){
  return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(provider.marketCheck(op,feed.calendar()));
 }
 @GetMapping("/snapshot") public Map<String,Object> snapshot(@RequestParam String code,jakarta.servlet.http.HttpServletResponse response){response.setHeader("Cache-Control","no-store");return provider.snapshot(code);}
 @GetMapping("/chart") public Map<String,Object> chart(@RequestParam String code,@RequestParam(defaultValue="1d") String interval,jakarta.servlet.http.HttpServletResponse response){response.setHeader("Cache-Control","no-store");return provider.history(code,interval);}
 @ExceptionHandler(RuntimeException.class) public ResponseEntity<Map<String,String>> error(Exception e){return ResponseEntity.status(e instanceof KisTransport.Failure?503:400).cacheControl(CacheControl.noStore()).body(Map.of("status",e instanceof KisTransport.Failure?e.getMessage():"INVALID_MARKET_DATA","source","KIS","readOnly","true"));}
}
