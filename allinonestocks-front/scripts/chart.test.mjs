import assert from "node:assert/strict";
import { ChartBuffer, chartTime } from "../src/utils/chart.ts";
let passed = 0;
const check = (name, run) => {
  run();
  passed++;
  console.log("PASS " + name);
};
const t = Date.parse("2026-11-21T00:00:00Z");
const q = (time, price = 100, extra = {}) => ({
  code: "D00001",
  source: "DEMO",
  generation: "a",
  price,
  sourceTime: time,
  receivedAt: time,
  valid: true,
  volume: time - t + 1,
  ...extra,
});
const b = (extra = {}) => ({
  time: t,
  open: 100,
  high: 110,
  low: 90,
  close: 105,
  firstSourceTime: t,
  lastSourceTime: t + 1000,
  lastVolume: 1001,
  provenance: "RECORDED",
  ...extra,
});
const hist = (bars, extra = {}) => ({
  code: "D00001",
  mode: "DEMO",
  source: "DEMO",
  interval: "1m",
  generation: "a",
  status: "OK",
  bars,
  ...extra,
});
check("single tick OHLC", () => {
  const m = new ChartBuffer("D00001", "DEMO");
  m.accept(q(t), t);
  assert.deepEqual(
    [
      m.values()[0].open,
      m.values()[0].high,
      m.values()[0].low,
      m.values()[0].close,
    ],
    [100, 100, 100, 100],
  );
});
check("OHLC intraminute", () => {
  const m = new ChartBuffer("D00001", "DEMO");
  [100, 120, 90, 110].forEach((p, i) => m.accept(q(t + i * 1000, p), t + 4000));
  const a = m.values()[0];
  assert.deepEqual([a.open, a.high, a.low, a.close], [100, 120, 90, 110]);
});
check("minute boundary", () => {
  const m = new ChartBuffer("D00001", "DEMO");
  m.accept(q(t + 59999), t + 59999);
  m.accept(q(t + 60000), t + 60000);
  assert.equal(m.values().length, 2);
});
check("duplicate and reverse ignored", () => {
  const m = new ChartBuffer("D00001", "DEMO");
  m.accept(q(t + 1000), t + 1000);
  assert.equal(m.accept(q(t + 1000), t + 1000), null);
  assert.equal(m.accept(q(t), t + 1000), null);
});
check(
  "buffered live close survives late snapshot and retains historical extrema",
  () => {
    const m = new ChartBuffer("D00001", "DEMO");
    m.accept(q(t + 3000, 108), t + 3000);
    assert.ok(m.merge(hist([b()]), t + 3000));
    assert.deepEqual(
      [
        m.values()[0].open,
        m.values()[0].high,
        m.values()[0].low,
        m.values()[0].close,
      ],
      [100, 110, 90, 108],
    );
  },
);
check("newer snapshot wins over older buffered close", () => {
  const m = new ChartBuffer("D00001", "DEMO");
  m.accept(q(t, 100), t);
  m.merge(hist([b()]), t + 3000);
  assert.equal(m.values()[0].close, 105);
});
check("out-of-order duplicate history normalized", () => {
  const m = new ChartBuffer("D00001", "DEMO");
  assert.ok(
    m.merge(
      hist([
        b({
          time: t + 60000,
          firstSourceTime: t + 60000,
          lastSourceTime: t + 60000,
        }),
        b(),
        b(),
      ]),
      t + 60000,
    ),
  );
  assert.deepEqual(
    m.values().map((v) => v.time),
    [t, t + 60000],
  );
});
check("other symbol quote and history rejected", () => {
  const m = new ChartBuffer("D00002", "DEMO");
  assert.equal(m.accept(q(t), t), null);
  assert.equal(m.merge(hist([b()]), t + 3000), false);
});
check("source separation", () => {
  const m = new ChartBuffer("D00001", "DEMO");
  assert.equal(m.accept(q(t, 100, { source: "LIVE" }), t), null);
  assert.equal(m.merge(hist([b()], { source: "LIVE" }), t + 3000), false);
});
check("nonpositive noninteger and infinite prices", () => {
  for (const p of [0, -1, NaN, Infinity, 1.1])
    assert.equal(new ChartBuffer("D00001", "DEMO").accept(q(t, p), t), null);
});
check("stale and future event times", () => {
  const m = new ChartBuffer("D00001", "DEMO");
  assert.equal(m.accept(q(t), t + 20001), null);
  assert.equal(m.accept(q(t + 2001), t), null);
});
check("invalid historical OHLC rejected atomically", () => {
  const m = new ChartBuffer("D00001", "DEMO");
  assert.equal(m.merge(hist([b(), b({ low: 200 })]), t + 3000), false);
  assert.equal(m.values().length, 0);
});
check("restart clears old session and rejects late old snapshot/event", () => {
  const m = new ChartBuffer("D00001", "DEMO");
  m.accept(q(t), t);
  assert.ok(m.accept(q(t + 1000, 101, { generation: "b" }), t + 1000).reset);
  assert.equal(m.merge(hist([b()]), t + 3000), false);
  assert.equal(m.accept(q(t + 2000), t + 2000), null);
  assert.equal(m.values()[0].open, 101);
});
check("empty and unsupported histories explicit", () => {
  const m = new ChartBuffer("005930", "LIVE");
  assert.ok(
    m.merge(
      hist([], {
        code: "005930",
        source: "LIVE",
        mode: "LIVE",
        status: "UNSUPPORTED",
      }),
      t,
    ),
  );
});
check("Seoul display without shifting epoch", () => {
  assert.equal(chartTime(t), "09:00");
  assert.equal(b().time, t);
});
check("bounded 120 bars", () => {
  const m = new ChartBuffer("D00001", "DEMO");
  for (let i = 0; i < 150; i++) m.accept(q(t + i * 60000), t + i * 60000);
  assert.equal(m.values().length, 120);
});
check("simulated and recorded provenance retained", () => {
  const m = new ChartBuffer("D00001", "DEMO");
  m.accept(q(t + 3000, 108), t + 3000);
  m.merge(hist([b({ provenance: "SIMULATED" })]), t + 3000);
  assert.equal(m.values()[0].provenance, "MIXED");
});
check("synthetic wire history and live history retain distinct identities", () => {
  const synthetic = new ChartBuffer("005930", "LIVE", "1m", "SYNTHETIC");
  const live = new ChartBuffer("005930", "LIVE");
  const payload = hist([b()], {code:"005930", mode:"LIVE", source:"SYNTHETIC"});
  assert.equal(synthetic.merge(payload, t + 2000), true);
  assert.equal(live.merge(payload, t + 2000), false);
  assert.equal(synthetic.merge({...payload, source:"LIVE"}, t + 2000), false);
  assert.equal(live.merge({...payload, source:"LIVE"}, t + 2000), true);
});
console.log(JSON.stringify({ passed, failed: 0 }));
