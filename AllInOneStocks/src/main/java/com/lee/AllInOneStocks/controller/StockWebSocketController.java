package com.lee.AllInOneStocks.controller;
import com.lee.AllInOneStocks.service.KisWebSocketService;
import lombok.RequiredArgsConstructor;
import org.springframework.messaging.handler.annotation.*;
import org.springframework.stereotype.Controller;
import org.springframework.context.event.EventListener;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import java.util.*;

@Controller @RequiredArgsConstructor
public class StockWebSocketController {
 private final KisWebSocketService kis;
 private final Map<String,Set<String>> sessions=new HashMap<>();
 @MessageMapping("/subscribe/{code}")
 public synchronized void subscribe(@DestinationVariable String code,@Header("simpSessionId") String session) {
  if(!kis.isReadOnlySession())kis.subscribeToStock(code);
  sessions.computeIfAbsent(session,k->new HashSet<>()).add(code);
 }
 @MessageMapping("/unsubscribe/{code}")
 public synchronized void unsubscribe(@DestinationVariable String code,@Header("simpSessionId") String session) {
  var codes=sessions.get(session);if(codes!=null)codes.remove(code);
  if(sessions.values().stream().noneMatch(s->s.contains(code)))if(!kis.isReadOnlySession())kis.unsubscribe(code);
 }
 @EventListener public synchronized void disconnected(SessionDisconnectEvent event) {
  var codes=sessions.remove(event.getSessionId());
  if(codes!=null)for(String code:codes)if(sessions.values().stream().noneMatch(s->s.contains(code)))if(!kis.isReadOnlySession())kis.unsubscribe(code);
 }
}
