export type ChartInterval = "1m" | "1d";
export type ChartMode = "DEMO" | "LIVE" | "PAPER_FIXTURE";
export type Provenance = "RECORDED" | "SIMULATED" | "MIXED";
export interface Candle {
  time: number;
  open: number;
  high: number;
  low: number;
  close: number;
  firstSourceTime: number;
  lastSourceTime: number;
  lastVolume: number;
  provenance: Provenance;
  volume?: number | null;
  volumeProvenance?: "SIMULATED" | "OBSERVED_PARTIAL" | "PROVIDER_INTERVAL" | "UNAVAILABLE";
  complete?: boolean;
}
export interface ChartQuote {
  code: string;
  source: string;
  price: number;
  sourceTime: number;
  receivedAt: number;
  volume: number;
  valid: boolean;
  generation?: string;
  volumeSemantics?: "SESSION_CUMULATIVE";
}
export interface ChartHistory {
  code: string;
  mode: ChartMode;
  source: string;
  interval: string;
  generation: string;
  status: "OK" | "EMPTY" | "UNSUPPORTED";
  bars: Candle[];
}
const minute = (time: number) => Math.floor(time / 60000) * 60000;
const positive = (n: number) => Number.isSafeInteger(n) && n > 0;
export const seoulDay = (t: number) => Math.floor((t + 9 * 3600000) / 86400000) * 86400000 - 9 * 3600000;
export const virtualTradingDay = (t: number) => ![0, 6].includes(new Date(t + 9 * 3600000).getUTCDay());
const bucket = (t: number, interval: ChartInterval) => interval === "1d" ? seoulDay(t) : minute(t);
export const simulatedVolume = (code: string, start: number, last: number) =>
  (Math.floor((last - start) / 1000) + 1) * (1 + ((Math.floor(start / 60000) + (code === "D00002" ? 7 : 0)) % 19 + 19) % 19);
const validBar = (b: Candle, now: number, interval: ChartInterval) =>
  positive(b.time) &&
  bucket(b.time, interval) === b.time &&
  (interval !== "1d" || virtualTradingDay(b.time)) &&
  [b.open, b.high, b.low, b.close].every(positive) &&
  b.low <= Math.min(b.open, b.close) &&
  b.high >= Math.max(b.open, b.close) &&
  Number.isSafeInteger(b.firstSourceTime) &&
  Number.isSafeInteger(b.lastSourceTime) &&
  Number.isSafeInteger(b.lastVolume) &&
  bucket(b.firstSourceTime, interval) === b.time &&
  bucket(b.lastSourceTime, interval) === b.time &&
  b.firstSourceTime <= b.lastSourceTime &&
  b.lastSourceTime <= now + 2000 &&
  (b.volume == null || (Number.isSafeInteger(b.volume) && b.volume >= 0)) &&
  ["RECORDED", "SIMULATED", "MIXED"].includes(b.provenance);
const provenance = (a: Provenance, b: Provenance): Provenance =>
  a === b ? a : "MIXED";
export function mergeCandle(a: Candle, b: Candle): Candle {
  const first = a.firstSourceTime <= b.firstSourceTime ? a : b;
  const last =
    a.lastSourceTime > b.lastSourceTime ||
    (a.lastSourceTime === b.lastSourceTime && a.lastVolume > b.lastVolume)
      ? a
      : b;
  return {
    time: a.time,
    open: first.open,
    high: Math.max(a.high, b.high),
    low: Math.min(a.low, b.low),
    close: last.close,
    firstSourceTime: first.firstSourceTime,
    lastSourceTime: last.lastSourceTime,
    lastVolume: last.lastVolume,
    provenance: provenance(a.provenance, b.provenance),
    volume: last.volume, volumeProvenance: last.volumeProvenance, complete: last.complete,
  };
}
/** Shared bounded OHLC state; no prices or authentication are written back to trading. */
export class ChartBuffer {
  readonly code: string;
  readonly mode: ChartMode;
  readonly interval: ChartInterval;
  readonly source: ChartMode | "SYNTHETIC";
  private cumulative = new CumulativeVolume();
  generation = "";
  private bars = new Map<number, Candle>();
  private retired = new Set<string>();
  constructor(code: string, mode: ChartMode, interval: ChartInterval = "1m", source: ChartMode | "SYNTHETIC" = mode) {
    this.code = code;
    this.mode = mode;
    this.interval = interval;
    this.source = source;
  }
  values() {
    return [...this.bars.values()].sort((a, b) => a.time - b.time);
  }
  private trim() {
    while (this.bars.size > (this.interval === "1d" ? 240 : 120))
      this.bars.delete(Math.min(...this.bars.keys()));
  }
  accept(
    q: ChartQuote,
    now = Date.now(),
  ): { bar: Candle | null; reset: boolean } | null {
    if (
      q.code !== this.code ||
      q.source !== this.source ||
      !q.valid ||
      !q.generation ||
      this.retired.has(q.generation) ||
      !positive(q.price) ||
      !positive(q.sourceTime) ||
      !positive(q.receivedAt) ||
      !Number.isSafeInteger(q.volume) ||
      q.volume < 0 ||
      q.sourceTime > now + 2000 ||
      q.receivedAt > now + 2000 ||
      q.sourceTime > q.receivedAt + 2000 ||
      now - q.sourceTime > 20000 ||
      now - q.receivedAt > 20000
    )
      return null;
    const reset = !!this.generation && this.generation !== q.generation;
    if (reset) {
      this.retired.add(this.generation);
      this.bars.clear();
      this.cumulative = new CumulativeVolume();
    }
    this.generation = q.generation;
    if (this.interval === "1d" && (!virtualTradingDay(q.sourceTime) || this.mode !== "DEMO")) return reset ? { bar: null, reset } : null;
    const t = bucket(q.sourceTime, this.interval),
      last = this.values().at(-1);
    if (
      last &&
      (t < last.time ||
        q.sourceTime < last.lastSourceTime ||
        (q.sourceTime === last.lastSourceTime && q.volume <= last.lastVolume))
    )
      return null;
    const delta = this.mode === "LIVE" && q.volumeSemantics === "SESSION_CUMULATIVE"
      ? this.cumulative.accept(q.sourceTime, q.volume, `${q.generation}:${seoulDay(q.sourceTime)}`) : null;
    const tick: Candle = {
      time: t,
      open: q.price,
      high: q.price,
      low: q.price,
      close: q.price,
      firstSourceTime: q.sourceTime,
      lastSourceTime: q.sourceTime,
      lastVolume: q.volume,
      provenance: "RECORDED",
      volume: this.mode === "DEMO" ? simulatedVolume(this.code, t, q.sourceTime) : delta == null ? null : last?.time === t ? last.volume == null ? null : last.volume + delta : delta,
      volumeProvenance: this.mode === "DEMO" ? "SIMULATED" : delta == null ? "UNAVAILABLE" : "OBSERVED_PARTIAL",
      complete: false,
    };
    const bar = last?.time === t ? mergeCandle(last, tick) : tick;
    this.bars.set(t, bar);
    this.trim();
    return { bar, reset };
  }
  merge(history: ChartHistory, now = Date.now()): boolean {
    if (
      history.code !== this.code ||
      history.mode !== this.mode ||
      history.source !== this.source ||
      history.interval !== this.interval ||
      !history.generation ||
      (this.generation && history.generation !== this.generation) ||
      !["OK", "EMPTY", "UNSUPPORTED"].includes(history.status) ||
      !Array.isArray(history.bars) ||
      history.bars.length > (this.interval === "1d" ? 240 : 120) ||
      history.bars.some((b) => !validBar(b, now, this.interval)) ||
      (history.status !== "OK" && history.bars.length !== 0)
    )
      return false;
    this.generation = history.generation;
    // Merge by event boundaries, not response arrival time. Preserve buffered live extrema and close.
    for (const bar of history.bars) {
      const old = this.bars.get(bar.time);
      this.bars.set(bar.time, old ? mergeCandle(bar, old) : { ...bar });
    }
    this.trim();
    return true;
  }

  private observedGeneration = "";
  mergeKisBar(bar: Candle & {feedGeneration?:string}, historyGeneration: string, now=Date.now()): boolean {
    if(this.mode!=="LIVE"||this.interval!=="1m"||!bar.feedGeneration||!historyGeneration||(this.generation&&this.generation!==historyGeneration)||!validBar(bar,now,this.interval))return false;
    if(this.observedGeneration&&this.observedGeneration!==bar.feedGeneration) {
      for(const [time,old] of this.bars)if(old.volumeProvenance==="OBSERVED_PARTIAL")this.bars.delete(time);
    }
    this.observedGeneration=bar.feedGeneration;
    const prior=this.bars.get(bar.time);
    if(prior&&prior.lastSourceTime>bar.lastSourceTime)return false;
    // Server observed snapshot is authoritative for this partial interval, not additive to REST.
    this.generation=historyGeneration;this.bars.set(bar.time,{...bar});this.trim();return true;
  }
}
export const chartTime = (ms: number) =>
  new Intl.DateTimeFormat("ko-KR", {
    timeZone: "Asia/Seoul",
    hour: "2-digit",
    minute: "2-digit",
    hour12: false,
  }).format(ms);

/** Counter deltas require an explicitly declared cumulative source. Initial/reset intervals are unknown. */
export class CumulativeVolume {
  private previous: { time: number; value: number; session: string } | null = null;
  accept(time: number, value: number, session: string): number | null {
    if (!positive(time) || !Number.isSafeInteger(value) || value < 0 || !session) return null;
    const p = this.previous;
    if (p && time < p.time) return null;
    if (p && p.session === session && time === p.time && value <= p.value) return null;
    this.previous = { time, value, session };
    if (!p || p.session !== session || value < p.value) return null;
    return value - p.value;
  }
}
export const SMA_PERIODS = [5, 10, 20, 60, 120] as const;
/** Number of valid trading-day closes, not elapsed calendar days or minute closes. */
export function dailySma(bars: Candle[], period: number): { time: number; value: number }[] {
  if (!Number.isInteger(period) || period < 1) throw new Error("Invalid SMA period");
  const valid = [...new Map(bars.filter(b => positive(b.close)).map(b => [b.time, b])).values()].sort((a,b) => a.time-b.time);
  const out: { time: number; value: number }[] = [];
  for (let i = period - 1; i < valid.length; i++) {
    // Divide before adding to avoid integer sum overflow; display-only decimal precision.
    const value = valid.slice(i-period+1,i+1).reduce((sum,b)=>sum+b.close/period,0);
    out.push({time:valid[i].time,value});
  }
  return out;
}
export const chartDate = (ms: number) => new Intl.DateTimeFormat("ko-KR", {
  timeZone: "Asia/Seoul", year: "numeric", month: "2-digit", day: "2-digit",
}).format(ms);
