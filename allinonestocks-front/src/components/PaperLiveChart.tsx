import { useEffect, useRef, useState } from "react";
import { Client } from "@stomp/stompjs";
import SockJS from "sockjs-client";
import PriceChart from "./PriceChart";
import {
  kisRejection,
  type KisCursor,
  type KisTick,
  type KisEnvelope,
} from "../utils/kis";
import type { Candle, ChartQuote } from "../utils/chart";

type Props = {
  code: string;
  generation: string;
  environment: string;
  now: number;
};
export default function PaperLiveChart({
  code,
  generation,
  environment,
  now,
}: Props) {
  const bar = useRef<(value: Candle) => void>(() => {});
  const listener = useRef<(value: ChartQuote) => void>(() => {});
  const [connected, setConnected] = useState(false);
  const [last, setLast] = useState(0);
  useEffect(() => {
    let active = true;
    let cursor: KisCursor | null = null;
    const client = new Client({
      webSocketFactory: () => new SockJS("/ws-stomp"),
      reconnectDelay: 3000,
      connectionTimeout: 10000,
      onWebSocketClose: () => {
        if (active) setConnected(false);
      },
      onConnect: () => {
        if (!active) return;
        setConnected(true);
        client.subscribe("/topic/kis/" + code, (message) => {
          if (!active) return;
          try {
            const tick = JSON.parse(message.body) as KisTick &
              KisEnvelope & { minute?: Candle };
            if (
              kisRejection(tick, "TRADE", code, environment, generation, cursor)
            )
              return;
            cursor = { sequence: tick.sequence, sourceTime: tick.sourceTime };
            setLast(Math.min(tick.sourceTime, tick.receivedAt));
            if (tick.minute) bar.current(tick.minute);
          } catch {
            /* The next valid public market update can still be used. */
          }
        });
      },
    });
    client.activate();
    return () => {
      active = false;
      void client.deactivate();
    };
  }, [code, generation, environment]);
  return (
    <PriceChart
      code={code}
      mode="LIVE"
      kis
      listenerRef={listener}
      liveBarRef={bar}
      isConnected={connected}
      quoteFresh={connected && last > 0 && now - last <= 20000}
      now={now}
    />
  );
}
