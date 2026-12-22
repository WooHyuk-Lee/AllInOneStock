import {
  createChart,
  ColorType,
  CandlestickSeries,
  BarSeries,
  LineSeries,
  HistogramSeries,
  type Time,
} from "lightweight-charts";
import { SMA_PERIODS, type ChartInterval } from "../utils/chart";
export function createPriceChart(
  element: HTMLDivElement,
  interval: ChartInterval,
  selectedSma: Set<number>,
  formatTime: (t: Time) => string,
) {
  const chart = createChart(element, {
    width: element.clientWidth,
    height: element.clientHeight,
    layout: {
      background: { type: ColorType.Solid, color: "#ffffff" },
      textColor: "#64748b",
    },
    grid: { vertLines: { visible: false }, horzLines: { color: "#eef2f7" } },
    rightPriceScale: { borderVisible: false },
    timeScale: {
      borderColor: "#e2e8f0",
      timeVisible: interval === "1m",
      secondsVisible: false,
      minBarSpacing: 5,
      tickMarkFormatter: formatTime,
    },
    localization: {
      timeFormatter: formatTime,
    },
  });
  const prices = {
    priceFormat: {
      type: "custom" as const,
      formatter: (p: number) => `${p.toLocaleString("ko-KR")}원`,
      minMove: 1,
    },
  };
  const colors = { upColor: "#dc2626", downColor: "#2563eb" };
  const candles = chart.addSeries(CandlestickSeries, {
    ...prices,
    ...colors,
    borderVisible: false,
    wickUpColor: colors.upColor,
    wickDownColor: colors.downColor,
  });
  const bars = chart.addSeries(BarSeries, {
    ...prices,
    ...colors,
    visible: false,
    thinBars: false,
  });
  const line = chart.addSeries(LineSeries, {
    ...prices,
    visible: false,
    color: "#2563eb",
    lineWidth: 2,
  });
  const volume = chart.addSeries(
    HistogramSeries,
    {
      priceFormat: {
        type: "custom",
        formatter: (v: number) => `${v.toLocaleString("ko-KR")}주`,
        minMove: 1,
      },
      priceLineVisible: false,
      lastValueVisible: false,
    },
    1,
  );
  chart.panes()[1].setHeight(Math.round(element.clientHeight * 0.24));
  const maColors = ["#b45309", "#7c3aed", "#15803d", "#0369a1", "#be185d"];
  const averages = SMA_PERIODS.map((period, i) =>
    chart.addSeries(LineSeries, {
      color: maColors[i],
      lineWidth: 1,
      priceLineVisible: false,
      lastValueVisible: false,
      visible: interval === "1d" && selectedSma.has(period),
      priceFormat: {
        type: "custom",
        formatter: (p: number) =>
          `${p.toLocaleString("ko-KR", { maximumFractionDigits: 2 })}원`,
        minMove: 0.01,
      },
    }),
  );
  return { chart, candles, bars, line, volume, averages };
}
