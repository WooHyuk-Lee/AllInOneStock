package com.lee.AllInOneStocks.global.websocket;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lee.AllInOneStocks.service.MarketDataService;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import java.util.function.*;

public class KisWebSocketHandler extends TextWebSocketHandler {
 private final MarketDataService market;
 private final ObjectMapper mapper;
 private final Runnable failure, activity;
 private final Predicate<String> desired;
 private final BooleanSupplier current;
 public KisWebSocketHandler(MarketDataService market,ObjectMapper mapper,Runnable failure,Runnable activity,Predicate<String> desired,BooleanSupplier current) {
  this.market=market;this.mapper=mapper;this.failure=failure;this.activity=activity;this.desired=desired;this.current=current;
 }
 @Override public void afterConnectionEstablished(WebSocketSession s) throws Exception { if(!current.getAsBoolean())s.close(); else s.setTextMessageSizeLimit(65536); }
 @Override public void handleTextMessage(WebSocketSession s,TextMessage message) {
  if(!current.getAsBoolean())return;
  activity.run();
  try {
   String payload=message.getPayload();
   if(payload.startsWith("{")) {
    var root=mapper.readTree(payload);
    if("PINGPONG".equals(root.path("header").path("tr_id").asText()))s.sendMessage(message);
    else if(root.has("body") && !"0".equals(root.path("body").path("rt_cd").asText()))failure.run();
    return;
   }
   long received=System.currentTimeMillis();
   var events=new KisFrameParser().parse(payload,received);
   for(var e:events) {
    if(!desired.test(e.code()))continue;
    try {
    if(e.book()==null)market.accept("LIVE",e.code(),e.price(),e.timestamp(),received,e.volume(),e.change(),e.rate(),e.marketState());
    else market.book("LIVE",e.code(),e.timestamp(),e.book());
    } catch (IllegalArgumentException ignored) { market.rejected(); }
   }
  } catch(Exception ignored) { market.rejected(); }
 }
 @Override public void handleTransportError(WebSocketSession s,Throwable t) { if(current.getAsBoolean())failure.run(); }
 @Override public void afterConnectionClosed(WebSocketSession s,CloseStatus status) { if(current.getAsBoolean())failure.run(); }
}
