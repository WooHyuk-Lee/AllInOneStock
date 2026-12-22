export type InsightStatus = "OK" | "STALE" | "NOT_CONFIGURED" | "UNAVAILABLE" | "UNSUPPORTED";
export interface InsightPoint { period: string; value: number; preliminary: boolean }
export interface InsightSeries {
  indicatorId: string; name: string; country: string; unit: string; provider: string; seriesId: string;
  sourceUrl: string; description: string; frequency: string; status: InsightStatus; reason: string;
  period: string | null; value: number | null; previous: number | null; change: number | null;
  yearAgoChange: number | null; releasedAt: string | null; fetchedAt: string | null; lastAttemptAt: string | null;
  history: InsightPoint[];
}
export interface InsightNews {
  provider: string; region: string; topic: string; status: InsightStatus; reason: string; fetchedAt: string | null;
  items: { newsId: string; title: string; publisher: string | null; publishedAt: string; sourceUrl: string; provider: string }[];
}
export const statusLabels: Record<InsightStatus,string> = { OK: "조회 완료", STALE: "최신 확인 지연", NOT_CONFIGURED: "인증·설정 필요", UNAVAILABLE: "조회 불가", UNSUPPORTED: "연동 보류" };
export const reasonLabel = (reason: string) => ({ REFRESHING: "공식 제공자의 자료를 확인하고 있습니다.", RATE_LIMITED: "조회 한도에 도달했습니다. 잠시 후 다시 확인해 주세요.", TIMEOUT: "제공자 응답이 늦어지고 있습니다.", CONNECTION_FAILED: "제공자에 연결하지 못했습니다.", AUTH_FAILED: "제공자 인증을 확인해야 합니다.", PROVIDER_ERROR: "제공자 일시 장애입니다.", NO_DATA: "조회 가능한 자료가 없습니다.", OLD_OBSERVATION: "최신 기준 기간의 자료가 확인되지 않았습니다.", INVALID_RESPONSE: "제공자 응답을 검증하지 못했습니다.", INCONSISTENT_RANGE: "금리 상·하한의 기준일 또는 범위가 일치하지 않습니다." }[reason] || reason);
export function safeInsightLink(raw: string): string | null {
  try {
    const u = new URL(raw);
    if (!["http:","https:"].includes(u.protocol) || u.username || u.password || u.port || !u.hostname.includes(".") || /^[0-9.]+$/.test(u.hostname) || u.hostname.includes(":") || /\.(localhost|local|internal)$/.test(u.hostname) || raw.includes("\\")) return null;
    return u.href;
  } catch { return null; }
}
export function insightNumber(value: number | null): string { return value === null || !Number.isFinite(value) ? "—" : new Intl.NumberFormat("ko-KR", { maximumFractionDigits: 2 }).format(value); }
// Keep the two API series intact; combine only matching observations from one provider snapshot.
export function fredTargetRange(series: InsightSeries[]) {
  const lower=series.find(s=>s.indicatorId==="us-rate-lower"), upper=series.find(s=>s.indicatorId==="us-rate-upper");
  if (!lower || !upper || lower.provider!=="FRED" || upper.provider!=="FRED" || lower.unit!=="%" || upper.unit!=="%"
      || !["OK","STALE"].includes(lower.status) || !["OK","STALE"].includes(upper.status)
      || !lower.period || lower.period!==upper.period || !lower.fetchedAt || lower.fetchedAt!==upper.fetchedAt
      || lower.value===null || upper.value===null || !Number.isFinite(lower.value) || !Number.isFinite(upper.value)
      || lower.value>upper.value) return null;
  return { lower:lower.value, upper:upper.value, period:lower.period, fetchedAt:lower.fetchedAt, stale:lower.status==="STALE" || upper.status==="STALE" };
}
export function trendGeometry(points: InsightPoint[]) {
  const sorted = points.filter(p => Number.isFinite(p.value) && /^\d{4}-\d{2}(-\d{2})?$/.test(p.period)).sort((a,b)=>a.period.localeCompare(b.period));
  const min = Math.min(...sorted.map(p=>p.value)), max = Math.max(...sorted.map(p=>p.value));
  const dates=sorted.map(p=>Date.parse(p.period.length===7?p.period+"-01":p.period));
  const coords=sorted.map((p,i)=>({ ...p, x: 12+(dates[i]-dates[0])/(dates.at(-1)!-dates[0]||1)*376, y: 104-(p.value-min)/(max-min||1)*80 }));
  const path=coords.map((p,i)=>`${i===0 || dates[i]-dates[i-1]>(p.period.length===7?32:1)*86400000 ? "M":"L"}${p.x},${p.y}`).join(" ");
  return { coords, path, min, max };
}
