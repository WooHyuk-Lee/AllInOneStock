import api from "./axios";
import { getToken } from "./auth";
import { isAxiosError } from "axios";
import type { OrderRow } from "../types/trading";
export type Intent = {
  key: string;
  side: "BUY" | "SELL";
  stockCode: string;
  quantity: number;
  createdAt: number;
};
const prefix = "aio:pending:v1:";
export const notify = () => window.dispatchEvent(new Event("order-intent"));
export function pending(scope: string): Intent | null {
  const raw = localStorage.getItem(prefix + scope);
  if (!raw) return null;
  try {
    const p = JSON.parse(raw);
    if (
      !/^[A-Za-z0-9_-]{1,64}$/.test(p.key) ||
      !["BUY", "SELL"].includes(p.side) ||
      !/^[A-Z0-9]{6}$/.test(p.stockCode) ||
      !Number.isSafeInteger(p.quantity) ||
      p.quantity < 1 ||
      !Number.isFinite(p.createdAt)
    )
      throw Error();
    return p;
  } catch {
    throw Error(
      "저장된 주문 확인 정보가 손상되었습니다. 주문 내역을 확인해 주세요. 새 주문은 차단됩니다.",
    );
  }
}
export function rememberIntent(scope: string, intent: Intent) {
  localStorage.setItem(prefix + scope, JSON.stringify(intent));
  notify();
}
export function clearIntent(scope: string) {
  localStorage.removeItem(prefix + scope);
  notify();
}
export async function identity() {
  return (await api.get("/user/portfolio")).data as {
    scope: string;
    mode: string;
  };
}
export async function lookup(p: Intent) {
  return (
    await api.get<
      | { outcome: "CONFIRMED"; order: OrderRow }
      | { outcome: "NOT_FOUND_YET"; order: null }
    >("/orders/by-key", { params: { key: p.key } })
  ).data;
}
async function send(
  scope: string,
  p: Intent,
  retry: boolean,
  token: string | null,
) {
  if (!token || getToken() !== token)
    throw Error("계정이 변경되었습니다. 다시 로그인해 주세요.");
  try {
    await api.post(
      `/orders/${p.side.toLowerCase()}`,
      { stockCode: p.stockCode, quantity: p.quantity },
      {
        headers: { "Idempotency-Key": p.key, Authorization: "Bearer " + token },
      },
    );
    if (getToken() !== token) throw Error("계정이 변경되었습니다.");
    const result = await lookup(p);
    if (result.outcome !== "CONFIRMED")
      throw Error("결과를 다시 확인해 주세요.");
    clearIntent(scope);
    return result.order;
  } catch (error: unknown) {
    const status = isAxiosError(error) ? error.response?.status : undefined;
    // A first, explicit validation rejection did not commit. Ambiguous retries stay pending.
    if (!retry && status === 400) clearIntent(scope);
    throw Error(
      status === 409
        ? "기존 주문과 요청 내용이 다릅니다. 주문 내역을 확인해 주세요."
        : !retry && status === 400
          ? "주문이 거절되었습니다. 가용 현금·보유 수량·시세 상태를 확인해 주세요."
          : "주문 결과가 확인되지 않았습니다. 기존 주문을 먼저 조회해 주세요.",
    );
  }
}
export async function placeOrder(
  side: Intent["side"],
  stockCode: string,
  quantity: number,
) {
  if (!Number.isSafeInteger(quantity) || quantity < 1)
    throw Error("수량은 1 이상의 정수여야 합니다.");
  const token = getToken();
  const { scope } = await identity();
  return navigator.locks.request(prefix + scope, async () => {
    if (!token || getToken() !== token) throw Error("계정이 변경되었습니다.");
    if (pending(scope))
      throw Error(
        "미확정 주문이 있습니다. 상단 복구 안내에서 먼저 결과를 확인해 주세요.",
      );
    const p: Intent = {
      key: crypto.randomUUID(),
      side,
      stockCode,
      quantity,
      createdAt: Date.now(),
    };
    rememberIntent(scope, p);
    return send(scope, p, false, token);
  });
}
export async function retryOrder(scope: string, p: Intent) {
  const token = getToken();
  if ((await identity()).scope !== scope)
    throw Error("현재 계정이 변경되었습니다.");
  return navigator.locks.request(prefix + scope, async () => {
    if (pending(scope)?.key !== p.key)
      throw Error("주문 상태가 변경되었습니다. 다시 조회해 주세요.");
    return send(scope, p, true, token);
  });
}
