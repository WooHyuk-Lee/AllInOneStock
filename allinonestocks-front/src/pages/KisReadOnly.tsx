import { requestSequence } from "../utils/requestSequence";
import { isAxiosError } from "axios";
import { useCallback, useEffect, useRef, useState } from "react";
import { Client } from "@stomp/stompjs";
import SockJS from "sockjs-client";
import api from "../api/axios";
import PriceChart from "../components/PriceChart";
import type { Candle, ChartQuote } from "../utils/chart";
import {
  validKisTick,
  kisRejection,
  createKisRejections,
  countKisRejection,
  type KisCursor,
  type KisEnvelope,
  createKisMetrics,
  countKisMetric,
  type KisMetric,
  type KisBook,
  type KisTick,
} from "../utils/kis";
type Level = { price: number | string; quantity: number | string };
type Snapshot = {
  price?: number;
  receivedAt: number;
  kind: string;
  askLevels: Level[];
  bidLevels: Level[];
};
type Status = {
  gateA?: boolean;
  enabled: boolean;
  active: boolean;
  symbol: string;
  environment: string;
  marketState: string;
  restAttempts: number;
  restBudget: number;
  websocket: { connection: string; acknowledged: number; generation: string };
};
export default function KisReadOnly() {
  const [status, setStatus] = useState<Status | null>(null),
    [snapshot, setSnapshot] = useState<Snapshot | null>(null),
    [tick, setTick] = useState<KisTick | null>(null),
    [error, setError] = useState(""),
    [busy, setBusy] = useState(false),
    [chart, setChart] = useState(false),
    [now, setNow] = useState(Date.now()),
    [connected, setConnected] = useState(false);
  const ignored = useRef<(q: ChartQuote) => void>(() => {}),
    barRef = useRef<(b: Candle) => void>(() => {});
  const snapshotRequest = useRef<AbortController | null>(null);
  const metrics = useRef(createKisMetrics());
  const rejects = useRef(createKisRejections());
  const authority = useRef<{
    generation: string | null;
    environment: string;
    symbol: string;
  }>({ generation: null, environment: "", symbol: "" });
  const metric = useCallback(
    (key: KisMetric) => countKisMetric(metrics.current, key),
    [],
  );
  useEffect(() => {
    if (tick) metric("tradeReactCommits");
  }, [tick, metric]);
  useEffect(() => {
    if (snapshot?.kind === "WEBSOCKET_BOOK") metric("bookReactCommits");
  }, [snapshot, metric]);
  const code = status?.symbol ?? "005930";
  const [access, setAccess] = useState<"pending" | "allowed" | "denied">(
    "pending",
  );
  const authorized = access === "allowed";
  useEffect(() => {
    const sequence = requestSequence(),
      abort = new AbortController();
    const clear = () => {
      snapshotRequest.current?.abort();
      setBusy(false);
      authority.current = { generation: null, environment: "", symbol: "" };
      setTick(null);
      setSnapshot(null);
      setChart(false);
    };
    const update = async () => {
      const latest = sequence.begin();
      try {
        const { data } = await api.get<Status>("/market/kis/status", {
          signal: abort.signal,
        });
        if (!latest()) return;
        if (
          authority.current.generation !== data.websocket.generation ||
          authority.current.environment !== data.environment ||
          authority.current.symbol !== data.symbol
        )
          clear();
        authority.current = {
          generation: data.websocket.generation,
          environment: data.environment,
          symbol: data.symbol,
        };
        setStatus(data);
        setAccess("allowed");
        setError("");
      } catch (e) {
        if (latest()) {
          clear();
          setStatus(null);
          setAccess(
            isAxiosError(e) && [401, 403].includes(e.response?.status ?? 0)
              ? "denied"
              : "pending",
          );
          setError("상태 확인 실패");
        }
      }
    };
    void update();
    const timer = setInterval(() => {
      setNow(Date.now());
      void update();
    }, 3000);
    return () => {
      sequence.invalidate();
      abort.abort();
      snapshotRequest.current?.abort();
      clearInterval(timer);
      authority.current = { generation: null, environment: "", symbol: "" };
    };
  }, []);
  useEffect(() => {
    if (!authorized) return;
    let active = true,
      epoch: string | null = null;
    let tradeCursor: KisCursor | null = null,
      bookCursor: KisCursor | null = null;
    let highestSequence = 0;
    const client = new Client({
      webSocketFactory: () => new SockJS("/ws-stomp"),
      debug: () => {},
      reconnectDelay: 3000,
      connectionTimeout: 10000,
      onWebSocketClose: () => {
        if (active) setConnected(false);
      },
      onConnect: () => {
        if (!active) return;
        setConnected(true);
        const receive = (body: string, channel: "TRADE" | "ORDERBOOK") => {
          const isTrade = channel === "TRADE";
          metric(isTrade ? "tradeReceived" : "bookReceived");
          if (!active) return;
          try {
            const q = JSON.parse(body) as KisTick &
              KisBook &
              KisEnvelope & { minute: Candle };
            const a = authority.current;
            if (epoch !== a.generation) {
              epoch = a.generation;
              tradeCursor = null;
              bookCursor = null;
              highestSequence = 0;
            }
            const reason = kisRejection(
              q,
              channel,
              code,
              a.environment,
              a.generation,
              isTrade ? tradeCursor : bookCursor,
            );
            if (!reason || reason === "SEQUENCE" || reason === "DUPLICATE") {
              if (q.sequence < highestSequence)
                metric("stompSequenceRegressions");
              highestSequence = Math.max(highestSequence, q.sequence);
            }
            if (reason) {
              countKisRejection(rejects.current, reason);
              metric(isTrade ? "tradeRejected" : "bookRejected");
              return;
            }
            const cursor = { sequence: q.sequence, sourceTime: q.sourceTime };
            if (isTrade) {
              tradeCursor = cursor;
              metric("tradeAccepted");
              setTick(q);
              barRef.current(q.minute);
            } else {
              bookCursor = cursor;
              metric("bookAccepted");
              setSnapshot((old) => ({
                ...q,
                price: old?.price,
                kind: "WEBSOCKET_BOOK",
              }));
            }
          } catch {
            countKisRejection(rejects.current, "INVALID_FIELD");
            metric(isTrade ? "tradeRejected" : "bookRejected");
          }
        };
        client.subscribe(`/topic/kis/${code}`, (m) => receive(m.body, "TRADE"));
        client.subscribe(`/topic/kis/orderbook/${code}`, (m) =>
          receive(m.body, "ORDERBOOK"),
        );
      },
    });
    client.activate();
    return () => {
      active = false;
      void client.deactivate();
    };
  }, [code, metric, authorized]);
  const refresh = async () => {
    snapshotRequest.current?.abort();
    const req = new AbortController();
    snapshotRequest.current = req;
    setBusy(true);
    setError("");
    try {
      const { data } = await api.get<Snapshot>("/market/kis/snapshot", {
        params: { code },
        signal: req.signal,
        timeout: 20000,
      });
      if (!req.signal.aborted)
        setSnapshot((old) => (old?.kind === "WEBSOCKET_BOOK" ? old : data));
    } catch {
      if (!req.signal.aborted)
        setError(
          "KIS 조회 실패 또는 미설정 · 마지막 수신값은 새 체결이 아닙니다.",
        );
    } finally {
      if (!req.signal.aborted) setBusy(false);
    }
  };
  // The 3-second repaint clock can predate a newly received tick by >2 seconds.
  // Validate against the actual local clock, not that earlier polling snapshot.
  const fresh =
    !!tick &&
    connected &&
    status?.websocket.connection === "CONNECTED" &&
    tick.generation === status.websocket.generation &&
    validKisTick(tick, code);
  if (!authorized)
    return (
      <main id="content" className="page panel">
        <h1>KIS 운영 진단</h1>
        <p role="status">
          {access === "denied"
            ? "운영자 권한이 필요합니다."
            : error || "접근 권한 확인 중"}
        </p>
      </main>
    );
  return (
    <main id="content" className="page">
      <div className="page-heading">
        <div>
          <p className="eyebrow">Market data · Read only</p>
          <h1>KIS 시장 데이터 · 읽기 전용</h1>
          <p className="subtitle">
            DEMO 합성 시세와 분리된 조회 화면입니다. 실제 주문과 자체 가상
            체결은 연결하지 않습니다.
          </p>
        </div>
      </div>
      <section className="panel section">
        <h2>
          {code} · {code === "005930" ? "삼성전자" : "SK하이닉스"}
        </h2>
        <p className="fine-print" role="status">
          {status?.enabled
            ? "KIS " + status.environment
            : "KIS 미설정 · 외부 연동 OFF"}{" "}
          · {status?.active ? "검증 세션 진행" : "세션 비활성"} ·{" "}
          {status?.marketState ?? "시장 상태 미확인"}
        </p>
        <p className="fine-print">
          브라우저 전달: {connected ? "연결" : "대기"} / 공급자:{" "}
          {status?.websocket.connection ?? "OFF"} / 구독 승인{" "}
          {status?.websocket.acknowledged ?? 0}/{status?.gateA ? 3 : 2}
        </p>
        <p className="fine-print">
          REST 사용 {status?.restAttempts ?? 0}/{status?.restBudget ?? 12} ·
          표시 시세로 주문할 수 없습니다.
        </p>
        <div className="metric metric-feature">
          <span>마지막 확인 가격 · 원</span>
          <strong>
            {(tick?.price ?? snapshot?.price)?.toLocaleString("ko-KR") ?? "—"}원
          </strong>
        </div>
        <p className="fine-print">
          {fresh
            ? "최근 체결 수신 (20초 이내)"
            : "체결 대기·지연 또는 마지막 snapshot"}{" "}
          · 수신{" "}
          {tick?.receivedAt || snapshot?.receivedAt
            ? new Date(
                tick?.receivedAt ?? snapshot!.receivedAt,
              ).toLocaleTimeString("ko-KR", { timeZone: "Asia/Seoul" })
            : "—"}
        </p>
        <p className="fine-print">
          REST 현재가는 체결시각이 없는 snapshot입니다. 거래일·휴장·정지 여부를
          시계만으로 확정하지 않습니다.
        </p>
        <button
          className="button button-primary"
          disabled={!status?.active || busy}
          onClick={() => void refresh()}
        >
          {busy ? "조회 중" : "현재가·호가 조회 (최대 2회)"}
        </button>{" "}
        <button
          className="button button-quiet"
          disabled={!status?.active || status.gateA}
          onClick={() => setChart(true)}
        >
          차트 이력 조회
        </button>
        {error && <p role="alert">{error}</p>}
      </section>
      <section className="panel section">
        <h2>호가 · KIS</h2>
        <p>
          {snapshot?.receivedAt && now - snapshot.receivedAt > 20000
            ? "20초 경과 · 지연 snapshot"
            : "마지막 수신 호가"}{" "}
          · 단위 원 / 주
        </p>
        <div className="table-scroll">
          <table className="data-table">
            <thead>
              <tr>
                <th>매도 잔량</th>
                <th>매도 가격</th>
                <th>매수 가격</th>
                <th>매수 잔량</th>
              </tr>
            </thead>
            <tbody>
              {snapshot?.askLevels.map((a, i) => (
                <tr key={i}>
                  <td>{Number(a.quantity).toLocaleString("ko-KR")}</td>
                  <td>{Number(a.price).toLocaleString("ko-KR")}</td>
                  <td>
                    {Number(snapshot.bidLevels[i]?.price).toLocaleString(
                      "ko-KR",
                    )}
                  </td>
                  <td>
                    {Number(snapshot.bidLevels[i]?.quantity).toLocaleString(
                      "ko-KR",
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        {!snapshot && (
          <p>호가 데이터가 없습니다. DEMO 가격으로 대체하지 않습니다.</p>
        )}
      </section>
      {chart && (
        <PriceChart
          code={code}
          mode="LIVE"
          kis
          onKisMetric={metric}
          listenerRef={ignored}
          liveBarRef={barRef}
          isConnected={
            status?.websocket.connection === "CONNECTED" && connected
          }
          quoteFresh={fresh}
          now={now}
        />
      )}
      <details className="panel section">
        <summary>검증 상태 · 시세 내용 제외</summary>
        <p className="fine-print">
          수신·검증·React 반영 횟수입니다. React 일괄 처리로 메시지 수와 화면
          반영 횟수는 다를 수 있습니다.
        </p>
        <pre
          data-testid="kis-telemetry"
          style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}
        >
          {JSON.stringify(
            {
              ...metrics.current,
              rejectionReasons: rejects.current,
              observedAt: now,
              generation: tick?.generation ?? null,
            },
            null,
            2,
          )}
        </pre>
      </details>
    </main>
  );
}
