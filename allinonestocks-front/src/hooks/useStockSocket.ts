import { useEffect, useState, useRef } from 'react';
import SockJS from 'sockjs-client';
import { Client } from '@stomp/stompjs';
import type { RealTimeStock, RealTimeOrderBook } from '../types/stock';

export const useStockSocket = (stockCode: string, onTrade?: (quote: RealTimeStock) => void, enabled = true) => {
  const tradeListener = useRef(onTrade);
  useEffect(() => { tradeListener.current = onTrade; }, [onTrade]);
  const [stockData, setStockData] = useState<RealTimeStock | null>(null);
  const [orderBook, setOrderBook] = useState<RealTimeOrderBook | null>(null);
  const [isConnected, setIsConnected] = useState(false);
  useEffect(() => {
    let active = true;
    let lastTrade = 0, lastVolume = -1, lastBook = 0;
    // A symbol switch must discard the previous subscription's visible quote immediately.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    setStockData(null); setOrderBook(null); setIsConnected(false);
    if (!enabled) return;
    const client = new Client({
      webSocketFactory: () => new SockJS('/ws-stomp'),
      reconnectDelay: 3000, connectionTimeout: 10000,
      heartbeatIncoming: 10000, heartbeatOutgoing: 10000,
      debug: () => {},
      onWebSocketClose: () => { if (active) { setIsConnected(false); setStockData(null); setOrderBook(null); } },
      onStompError: () => { if (active) setIsConnected(false); },
      onConnect: () => {
        if (!active) { void client.deactivate(); return; }
        setIsConnected(true);
        // A fresh socket gets fresh subscriptions; no stale subscription handles survive reconnect.
        lastTrade = 0; lastVolume = -1; lastBook = 0;
        client.subscribe(`/topic/stock/${stockCode}`, message => {
          try {
            const q = JSON.parse(message.body) as RealTimeStock;
            if (!active || q.code !== stockCode || q.source !== 'DEMO' || !q.valid) return;
            if (q.sourceTime < lastTrade || (q.sourceTime === lastTrade && q.volume <= lastVolume)) return;
            lastTrade = q.sourceTime; lastVolume = q.volume; setStockData(q);
            tradeListener.current?.(q);
          } catch { /* Ignore malformed public data. */ }
        });
        client.subscribe(`/topic/stock/orderbook/${stockCode}`, message => {
          try {
            const q = JSON.parse(message.body) as RealTimeOrderBook;
            if (!active || q.code !== stockCode || q.source !== "DEMO" || q.sourceTime <= lastBook) return;
            lastBook = q.sourceTime; setOrderBook(q);
          } catch { /* Ignore malformed public data. */ }
        });
        client.publish({destination: `/app/subscribe/${stockCode}`, body: ''});
      },
    });
    client.activate();
    return () => {
      active = false;
      if (client.connected) client.publish({destination: `/app/unsubscribe/${stockCode}`, body: ''});
      void client.deactivate(); // Also cancels a pending reconnect after unmount.
    };
  }, [stockCode, enabled]);
  return { stockData, orderBook, isConnected };
};
