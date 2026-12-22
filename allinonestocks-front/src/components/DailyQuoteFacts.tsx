import { chartDate } from "../utils/chart";
import { money } from "../utils/format";

export interface DailyFacts {
  time: number;
  previous: number | null;
  open: number;
  high: number;
  low: number;
}

export default function DailyQuoteFacts({ facts }: { facts: DailyFacts }) {
  return (
    <div className="daily-facts">
      <small>일봉 · {chartDate(facts.time)} · 원</small>
      <dl>
        {(
          [
            ["이전 일봉 종가", facts.previous],
            ["시가", facts.open],
            ["고가", facts.high],
            ["저가", facts.low],
          ] as const
        ).map(([label, value]) => (
          <div key={label}>
            <dt>{label}</dt>
            <dd>{money(value)}</dd>
          </div>
        ))}
      </dl>
    </div>
  );
}
