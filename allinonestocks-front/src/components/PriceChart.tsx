import type { DailyFacts } from "./DailyQuoteFacts";
import { useEffect, useRef, useState, type RefObject } from "react";
import {
  type Time,
  type UTCTimestamp,
} from "lightweight-charts";
import {createPriceChart} from "./createPriceChart";
import api from "../api/axios";
import { isAxiosError } from "axios";
import {
  ChartBuffer,
  chartTime, chartDate, dailySma, SMA_PERIODS, virtualTradingDay, seoulDay,
  type ChartInterval,
  type ChartMode,
  type ChartQuote,
  type ChartHistory,
  type Candle,
} from "../utils/chart";
import type {KisMetric} from "../utils/kis";
type Kind = "candlestick" | "bar" | "line";
const labels: Record<Kind, string> = {
  candlestick: "캔들스틱",
  bar: "OHLC 바",
  line: "선 차트",
};
export default function PriceChart({
  code,
  mode,
  kis = false,
  historyPath,
  syntheticDisplay = false,
  onKisMetric,
  onDailyFacts,
  liveBarRef,
  listenerRef,
  isConnected,
  quoteFresh,
  now,
}: {
  code: string;
  kis?: boolean;
  historyPath?: string;
  syntheticDisplay?: boolean;
  onDailyFacts?: (facts: DailyFacts | null) => void;
  onKisMetric?: (metric: KisMetric) => void;
  liveBarRef?: RefObject<(bar: Candle) => void>;
  mode: ChartMode;
  listenerRef: RefObject<(q: ChartQuote) => void>;
  isConnected: boolean;
  quoteFresh: boolean;
  now: number;
}) {
  const container = useRef<HTMLDivElement>(null);
  const select = useRef<(kind: Kind) => void>(() => {});
  const indicators = useRef<(period: number, visible: boolean) => void>(() => {});
  const selectedKind = useRef<Kind>("candlestick");
  const selectedSma = useRef(new Set<number>(SMA_PERIODS));
  const cache = useRef(new Map<string, ChartBuffer>());
  const [interval, setInterval] = useState<ChartInterval>("1d");
  const [enabled, setEnabled] = useState(new Set<number>(SMA_PERIODS));
  const reload = useRef<() => void>(() => {});
  const [kind, setKind] = useState<Kind>("candlestick");
  const [status, setStatus] = useState("과거 데이터 로딩 중");
  const [failed, setFailed] = useState(false);
  const [budgetSpent, setBudgetSpent] = useState(false);
  const [latest, setLatest] = useState<Candle | null>(null);
  useEffect(() => {
    if (!container.current) return;
    let active = true,
      abort: AbortController | null = null;
    const source = syntheticDisplay ? "SYNTHETIC" : mode;
    const prefix = `${code}:${mode}:${source}:`;
    const key = prefix + interval;
    for (const k of cache.current.keys()) if (!k.startsWith(prefix)) cache.current.delete(k);
    let buffer = cache.current.get(key) ?? new ChartBuffer(code, mode, interval, source);
    cache.current.set(key, buffer);
    const formatTime = (t: Time) => interval === "1d" ? chartDate(Number(t)*1000) : chartTime(Number(t)*1000);
    const {chart,candles,bars,line,volume,averages}=createPriceChart(container.current,interval,selectedSma.current,formatTime);
    indicators.current = (period, visible) => {
      const i = SMA_PERIODS.findIndex(p => p === period);
      if (i >= 0) averages[i].applyOptions({ visible: interval === "1d" && visible });
    };
    select.current = (type) => {
      candles.applyOptions({ visible: type === "candlestick" });
      bars.applyOptions({ visible: type === "bar" });
      line.applyOptions({ visible: type === "line" });
    };
    select.current(selectedKind.current);
    const ohlc = (b: Candle) => ({
      time: (b.time / 1000) as UTCTimestamp,
      open: b.open,
      high: b.high,
      low: b.low,
      close: b.close,
    });
    const initialize = (fit = true) => {
      const values = buffer.values();
      candles.setData(values.map(ohlc));
      bars.setData(values.map(ohlc));
      line.setData(
        values.map((b) => ({
          time: (b.time / 1000) as UTCTimestamp,
          value: b.close,
        })),
      );
      volume.setData(values.map(b => b.volume == null ? {time: (b.time/1000) as UTCTimestamp} : {
        time: (b.time/1000) as UTCTimestamp, value: b.volume,
        color: b.close >= b.open ? "#fca5a5" : "#93c5fd",
      }));
      averages.forEach((ma,i) => ma.setData(interval === "1d" ? dailySma(values,SMA_PERIODS[i]).map(p => ({time: (p.time/1000) as UTCTimestamp,value:p.value})) : []));
      const last = values.at(-1);
      setLatest(last ?? null);
      if (interval === "1d" && onDailyFacts) {
        onDailyFacts(last ? {
          time: last.time, previous: values.at(-2)?.close ?? null,
          open: last.open, high: last.high, low: last.low,
        } : null);
      }
      // Keep candles legible on mobile; earlier bars remain reachable by panning.
      if (fit) chart
        .timeScale()
        .setVisibleLogicalRange({
          from: Math.max(0, values.length - 45),
          to: values.length + 2,
        });
    };
    let kisGeneration = "";
    if (liveBarRef) liveBarRef.current = (bar) => {
      if (active && kisGeneration && interval === "1m" && buffer.mergeKisBar(bar,kisGeneration)) {initialize(false);onKisMetric?.("minuteChartApplied");}
    };
    const fetchHistory = (background = false) => {
      abort?.abort();
      abort = new AbortController();
      const request = abort;
      if (!background) setStatus("과거 데이터 로딩 중");
      setFailed(false);
      api
        .get<ChartHistory>(historyPath ?? (mode === "PAPER_FIXTURE" ? "/paper/fixture-chart" : kis ? "/market/kis/chart" : "/market/chart"), {
          params: { code, mode, interval, limit: interval === "1d" ? 240 : 120 },
          signal: request.signal,
          timeout: kis ? 30000 : 10000,
        })
        .then(({ data }) => {
          if (!active || request.signal.aborted) return;
          setBudgetSpent(false);
          if ((kis || mode === "PAPER_FIXTURE") && buffer.generation && data.generation !== buffer.generation) {
            buffer = new ChartBuffer(code, mode, interval, source); cache.current.set(key, buffer);
          }
          if (!buffer.merge(data)) throw new Error("Invalid history");
          kisGeneration = data.generation;
          initialize(!background);
          if(kis)onKisMetric?.(interval === "1d" ? "dailyHistoryApplied" : "minuteHistoryApplied");
          setStatus(
            data.status === "UNSUPPORTED"
              ? "과거 시세 미연결 · 일부 구간만 표시"
              : data.status === "EMPTY"
                ? "과거 시세 없음 · 일부 구간만 표시"
                : `${interval === "1d" ? "일봉" : "1분봉"} ${data.bars.length}개`,
          );
        })
        .catch((error: unknown) => {
          if (active && !request.signal.aborted) {
            const spent = isAxiosError(error) && error.response?.data?.status === "REST_BUDGET";
            setBudgetSpent(spent);
            setFailed(true);
            setStatus(spent
              ? "차트 조회 한도에 도달했습니다."
              : "이력 갱신 실패 · 이전 차트 유지");
          }
        });
    };
    listenerRef.current = (q) => {
      if (!active) return;
      const accepted = buffer.accept(q);
      if (!accepted) return;
      if (accepted.reset) {
        initialize();
        fetchHistory();
      } else if (accepted.bar) {
        initialize(false);
      }
    };
    initialize();
    reload.current = fetchHistory;
    fetchHistory();
    const fixtureRefresh = mode === "PAPER_FIXTURE" && interval === "1m"
      ? window.setInterval(() => fetchHistory(true), 3000) : undefined;
    const element = container.current;
    let width = element.clientWidth, height = element.clientHeight;
    const observer = new ResizeObserver(() => {
      const w = element.clientWidth, h = element.clientHeight;
      if (!active || !w || !h || (w === width && h === height)) return;
      width = w;
      height = h;
      chart.resize(w, h);
    });
    observer.observe(element);
    return () => {
      active = false;
      abort?.abort();
      listenerRef.current = () => {};
      if (liveBarRef) liveBarRef.current = () => {};
      select.current = () => {};
      reload.current = () => {};
      indicators.current = () => {};
      window.clearInterval(fixtureRefresh);
      observer.disconnect();
      chart.remove();
    };
  }, [code, mode, listenerRef, interval, kis, historyPath, syntheticDisplay, liveBarRef, onKisMetric, onDailyFacts]);
  const chartNotice =
    interval === "1d" && mode === "DEMO" && !virtualTradingDay(now) ? "주말 · 일봉 갱신 대기" :
    kis && !historyPath && !isConnected ? "연결 끊김" :
    kis && !historyPath && !quoteFresh ? "시세 대기 또는 지연" :
    kis && interval === "1d" && !syntheticDisplay ? "수정주가 기준" : null;
  return (
    <section className="panel chart-panel" aria-label="가격 차트">
      <div className="section-heading">
        <h2>가격 차트</h2>
        <small>원 · KST</small>
      </div>
      <div className="chart-controls">
      <div className="segment" role="group" aria-label="차트 시간 단위">
        <button aria-pressed={interval === "1d"} onClick={() => setInterval("1d")}>일봉</button>
        <button aria-pressed={interval === "1m"} onClick={() => setInterval("1m")}>1분봉</button>
      </div>
      <div className="segment" role="group" aria-label="차트 유형">
        {(Object.keys(labels) as Kind[]).map((type) => (
          <button
            key={type}
            aria-pressed={kind === type}
            onClick={() => {
              selectedKind.current = type;
              setKind(type);
              select.current(type);
            }}
          >
            {labels[type]}
          </button>
        ))}
      </div>
      </div>
      <fieldset className="chart-indicators" hidden={interval !== "1d"} disabled={interval !== "1d"}>
        <legend>이동평균선 (SMA)</legend>
        {SMA_PERIODS.map((period, i) => <label key={period} style={{color: ["#b45309", "#7c3aed", "#15803d", "#0369a1", "#be185d"][i]}}>
          <input type="checkbox" checked={enabled.has(period)} onChange={e => {
            const next = new Set(selectedSma.current);
            if (e.target.checked) next.add(period); else next.delete(period);
            selectedSma.current = next; setEnabled(next); indicators.current(period, e.target.checked);
          }} />{period}일
        </label>)}
      </fieldset>
      <div className="chart-status">
        {chartNotice && <span className="chart-feed">{chartNotice}</span>}
        <span className="fine-print">
          <span role="status">{latest || budgetSpent ? status : null}</span>
          {(failed || kis) && (
            <button className="text-link" disabled={budgetSpent} onClick={() => reload.current()}>
              다시 조회
            </button>
          )}
        </span>
      </div>
      <div className={latest ? "chart-plot" : "chart-plot chart-plot-empty"}>
      {!latest && <div className="plot-message" role="status">{failed ? "과거 시세를 불러오지 못했습니다." : status.includes("로딩") ? "차트 데이터를 불러오는 중입니다." : "표시할 가격 데이터가 없습니다."}</div>}
      <div
        ref={container}
        className="chart-container"
        role="img"
        aria-label={`${code} ${labels[kind]} · ${interval === "1d" ? "일봉" : "1분봉"} · 서울 시각 · 원화 · 하단 거래량`}
      />
      </div>
      <p className="fine-print">
        {latest
          ? `${interval === "1d" ? chartDate(latest.time) : chartTime(latest.time)} · ${latest.volumeProvenance === "OBSERVED_PARTIAL" ? "부분 관측 (미확정)" : latest.complete || (interval === "1d" ? latest.time < seoulDay(now) : latest.time + 60000 <= now) ? "완료 봉" : "진행 중 (잠정)"} · 시가 ${latest.open.toLocaleString()} · 고가 ${latest.high.toLocaleString()} · 저가 ${latest.low.toLocaleString()} · 종가 ${latest.close.toLocaleString()}원 · ${({ RECORDED: "기록", MIXED: "혼합", SIMULATED: "합성" })[latest.provenance]}`
          : null}
      </p>
      <p className="fine-print" aria-label="거래량 정보">
        거래량 {latest?.volume == null ? "미제공" : latest.volume.toLocaleString("ko-KR") + "주"}
        {latest?.volumeProvenance === "OBSERVED_PARTIAL" ? " · 일부 체결만 반영" :
          latest?.volume != null && (mode === "DEMO" || mode === "PAPER_FIXTURE" || syntheticDisplay) ? " · 합성" : ""}
      </p>
      <details className="chart-guide"><summary>차트 읽는 법 · 데이터 기준</summary>
        <p className="fine-print">빨강은 상승·보합, 파랑은 하락입니다. 일봉 수에는 이동평균 계산에 필요한 구간도 포함됩니다. 이동평균선은 일봉 종가 기준이며 이력이 부족하면 표시되지 않습니다. 진행 중인 봉은 잠정값입니다.</p>
        <p className="fine-print">
          {mode === "DEMO" ? "가상 평일 기준으로 생성한 시세와 거래량입니다. 기록은 실행 중 수신한 합성 시세이며 혼합 구간에는 생성한 이력도 포함됩니다."
            : mode === "PAPER_FIXTURE" || syntheticDisplay ? "가격과 거래량은 모두 합성 데이터입니다."
            : kis ? "KIS 일봉은 조회 시점의 수정주가, 당일 분봉은 원주가입니다. 구간 거래량과 연결 중 관측한 부분 거래량을 구분하며 누락 구간은 채우지 않습니다."
            : "실제 과거 시세와 확인되지 않은 거래량은 제공되지 않습니다."}
        </p>
        <p className="fine-print">차트는 참고용입니다. 주문 전 최신 호가와 거래 가능 상태를 확인하세요.</p>
      </details>
    </section>
  );
}
