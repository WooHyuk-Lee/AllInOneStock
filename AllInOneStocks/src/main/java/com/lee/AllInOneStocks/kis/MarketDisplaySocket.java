package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lee.AllInOneStocks.catalog.CatalogMarket;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.*;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import java.util.*;

/** Demand-paced UI delivery. One small response per browser credit, no per-peer event backlog. */
@Configuration
@EnableWebSocket
public class MarketDisplaySocket implements WebSocketConfigurer {
    private final CatalogMarket catalog;
    private final MarketSubscriptions market;
    private final KisReadOnlyConfig config;
    private final KisTransport transport;
    private final ObjectMapper mapper;
    private final String[] origins;
    public MarketDisplaySocket(CatalogMarket catalog,MarketSubscriptions market,KisReadOnlyConfig config,
              KisTransport transport,ObjectMapper mapper,@Value("${market.allowed-origins:http://localhost:5173,http://127.0.0.1:5173}") String[] origins) {
        this.catalog=catalog;this.market=market;this.config=config;this.transport=transport;this.mapper=mapper;this.origins=origins;
    }
    @Override public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(new Handler(),"/ws-market-detail/*").setAllowedOrigins(origins);
    }
    private static final long MIN_CREDIT_NANOS = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(150);

    static boolean acceptCredit(Map<String,Object> attributes, long nowNanos) {
        var previous = (Long) attributes.get("lastCreditNanos");
        if (previous != null && nowNanos - previous < MIN_CREDIT_NANOS) return false;
        attributes.put("lastCreditNanos", nowNanos);
        return true;
    }

    private class Handler extends TextWebSocketHandler {
        @Override public void afterConnectionEstablished(WebSocketSession peer) throws Exception {
            String path=Objects.requireNonNull(peer.getUri()).getPath();
            String code=path.substring(path.lastIndexOf('/')+1);
            try {
                if (!config.websocket || !config.plaintext) throw new KisTransport.Failure("STREAM_OFF");
                var item=catalog.require(code);
                market.join(peer.getId(),code);
                peer.getAttributes().put("code",code);peer.getAttributes().put("market",item.market());
                peer.setTextMessageSizeLimit(16);
            } catch (KisTransport.Failure ex) { peer.close(new CloseStatus(1008,ex.getMessage())); }
            catch (RuntimeException ex) { peer.close(CloseStatus.POLICY_VIOLATION); }
        }
        @Override protected void handleTextMessage(WebSocketSession peer,TextMessage message) throws Exception {
            String code=(String)peer.getAttributes().get("code");
            if (code==null || !"next".equals(message.getPayload()) || !transport.displayActive()) {
                peer.close(CloseStatus.POLICY_VIOLATION); return;
            }
            if (!acceptCredit(peer.getAttributes(),System.nanoTime())) {
                peer.close(new CloseStatus(1008,"CLIENT_RATE_LIMIT")); return;
            }
            long now=System.currentTimeMillis();
            var data=new LinkedHashMap<>(market.view(code,now));
            data.put("market",peer.getAttributes().get("market"));data.put("environment",config.environment);
            data.put("source",config.displaySource());data.put("observedAt",now);
            peer.sendMessage(new TextMessage(mapper.writeValueAsString(data)));
        }
        @Override public void afterConnectionClosed(WebSocketSession peer,CloseStatus status) {
            market.leave(peer.getId(),System.currentTimeMillis());
        }
    }
}
