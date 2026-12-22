import type { Portfolio } from "../types/trading";
export const money = (n: string | number | bigint | null | undefined) => {
  if (n == null || (typeof n === "number" && !Number.isSafeInteger(n)))
    return "—";
  try {
    return BigInt(n).toLocaleString("ko-KR");
  } catch {
    return "—";
  }
};
export const signed = (n: string | bigint | null) =>
  n == null ? "—" : (BigInt(n) > 0n ? "+" : "") + money(n);
export const tone = (n: string | number | bigint | null) =>
  n == null || Number(n) === 0
    ? "neutral"
    : Number(n) > 0
      ? "positive"
      : "negative";
export const seoulTime = (n: number) =>
  Number.isFinite(n)
    ? new Date(n).toLocaleTimeString("ko-KR", {
        timeZone: "Asia/Seoul",
        hourCycle: "h23",
      })
    : "—";
// Match the server's book-cost policy and HALF_UP rounding, without Number precision loss.
export function portfolioTotals(data: Portfolio) {
  if (
    !data.complete ||
    data.holdings.some((h) => h.cost == null || h.unrealizedPnl == null)
  )
    return { pnl: null, percent: null };
  const cost = data.holdings.reduce((sum, h) => sum + BigInt(h.cost!), 0n);
  const pnl = data.holdings.reduce(
    (sum, h) => sum + BigInt(h.unrealizedPnl!),
    0n,
  );
  if (cost === 0n) return { pnl, percent: null };
  const abs = pnl < 0n ? -pnl : pnl;
  const hundredths = (abs * 10000n * 2n + cost) / (cost * 2n);
  const sign = hundredths === 0n ? "" : pnl < 0n ? "-" : "+";
  const percent = `${sign}${hundredths / 100n}.${(hundredths % 100n).toString().padStart(2, "0")}%`;
  return { pnl, percent };
}
export const errorMessage = (error: unknown) =>
  error instanceof Error
    ? error.message
    : "요청을 완료하지 못했습니다. 다시 확인해 주세요.";
