export type ServiceView =
  | { mode: "PAPER"; source: "KIS" | "SYNTHETIC" }
  | { mode: "DEMO"; source: "DEMO" };

export function serviceView(value: unknown): ServiceView {
  if (value && typeof value === "object" && "mode" in value && "source" in value) {
    if (value.mode === "PAPER" && (value.source === "KIS" || value.source === "SYNTHETIC"))
      return { mode: "PAPER", source: value.source };
    if (value.mode === "DEMO" && value.source === "DEMO") return { mode: "DEMO", source: "DEMO" };
  }
  throw Error("서비스 구성을 확인할 수 없습니다.");
}
