// Market observations can omit today's date. Trades and publication times keep it.
const seoul = new Intl.DateTimeFormat("sv-SE", {
  timeZone: "Asia/Seoul", year: "numeric", month: "2-digit", day: "2-digit",
  hour: "2-digit", minute: "2-digit", second: "2-digit", hourCycle: "h23",
});
export function displayTime(value: number | string | null | undefined, kind: "quote" | "observation" | "published" | "trade", now = Date.now()) {
  if (value == null || value === "") return "—";
  const date = new Date(value);
  if (!Number.isFinite(date.getTime())) return "—";
  const stamp = seoul.format(date);
  const showDay = kind === "trade" || kind === "published" || stamp.slice(0,10) !== seoul.format(now).slice(0,10);
  const seconds = kind === "trade" || kind === "quote";
  return stamp.slice(showDay ? 0 : 11, seconds ? undefined : 16);
}
