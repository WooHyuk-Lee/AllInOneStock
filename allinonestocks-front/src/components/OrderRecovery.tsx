import type { OrderRow } from "../types/trading";
import { useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { getToken } from "../api/auth";
import {
  identity,
  pending,
  lookup,
  retryOrder,
  clearIntent,
  type Intent,
} from "../api/orders";
import { errorMessage, money } from "../utils/format";
import Dialog from "./Dialog";
export default function OrderRecovery({
  onConfirmed,
}: {
  onConfirmed?: (order: OrderRow) => void;
}) {
  const [item, setItem] = useState<{ scope: string; intent: Intent } | null>(
    null,
  );
  const [message, setMessage] = useState(""),
    [busy, setBusy] = useState(false),
    [confirmRetry, setConfirmRetry] = useState(false);
  useEffect(() => {
    let active = true,
      version = 0;
    const refresh = async () => {
      const ticket = ++version;
      setItem(null);
      setMessage("");
      setConfirmRetry(false);
      if (!getToken()) return;
      try {
        const who = await identity();
        const intent = pending(who.scope);
        if (active && ticket === version && intent)
          setItem({ scope: who.scope, intent });
      } catch (e) {
        if (active && ticket === version) setMessage(errorMessage(e));
      }
    };
    void refresh();
    for (const e of ["auth-change", "order-intent", "storage"])
      window.addEventListener(e, refresh);
    return () => {
      active = false;
      for (const e of ["auth-change", "order-intent", "storage"])
        window.removeEventListener(e, refresh);
    };
  }, []);
  const run = async (retry: boolean) => {
    if (!item || busy) return;
    const token = getToken();
    setBusy(true);
    setConfirmRetry(false);
    try {
      if ((await identity()).scope !== item.scope) {
        setItem(null);
        return;
      }
      if (retry) {
        const order = await retryOrder(item.scope, item.intent);
        if (getToken() !== token) return;
        if (onConfirmed) {
          onConfirmed(order);
          return;
        }
        setMessage(
          `확정 주문 #${order.id} · ${order.quantity}주 · 최종 거래금액 ${money(order.totalAmount)}원`,
        );
      } else {
        const result = await lookup(item.intent);
        if (getToken() !== token) return;
        if (result.outcome === "CONFIRMED") {
          clearIntent(item.scope);
          if (onConfirmed) {
            onConfirmed(result.order);
            return;
          }
          setMessage(
            `확정 주문 #${result.order.id} · ${result.order.type === "BUY" ? "매수" : "매도"} ${result.order.quantity}주 · ${money(result.order.totalAmount)}원`,
          );
        } else
          setMessage(
            "아직 체결 기록이 없습니다. 처리 중일 수 있으니 기존 주문을 다시 조회하세요.",
          );
      }
    } catch (e) {
      if (getToken() === token) setMessage(errorMessage(e));
    } finally {
      setBusy(false);
    }
  };
  if (!item && !message) return null;
  return (
    <section
      className={`recovery notice ${item ? "notice-warning" : ""}`}
      aria-label="주문 결과 복구"
    >
      {item && (
        <>
          <div className="recovery-heading">
            <span className="badge badge-warning">결과 확인 필요</span>
            <strong>
              미확정 주문 · {item.intent.side === "BUY" ? "매수" : "매도"}{" "}
              {item.intent.stockCode} {item.intent.quantity}주
            </strong>
          </div>
          <p>
            이미 체결됐을 수 있습니다. 결과를 확인할 때까지 새 주문은 제한됩니다.
          </p>
          <p>
            주문 요청 {new Date(item.intent.createdAt).toLocaleString("ko-KR")}
          </p>
          <p className="text-xs mt-2">
            기존 주문을 재시도하면 중복 체결되지 않습니다. 새 주문은 별도 거래로 처리됩니다.
          </p>
          {Date.now() - item.intent.createdAt > 7 * 86400000 && (
            <p>
              7일 이상 지난 요청입니다. 자동 삭제하지 않으니 주문 내역과
              대조하세요.
            </p>
          )}
          <div className="toolbar">
            <button
              className="button"
              disabled={busy}
              onClick={() => void run(false)}
            >
              {busy ? "확인 중..." : "결과 재조회"}
            </button>
            <button
              className="button"
              disabled={busy}
              onClick={() => setConfirmRetry(true)}
            >
              기존 주문 재시도
            </button>
            <Link to="/orders" className="underline text-xs">
              주문 내역 확인
            </Link>
          </div>
        </>
      )}
      {message && (
        <p role="status" className="mt-2">
          {message}
        </p>
      )}
      {confirmRetry && item && (
        <Dialog
          title="같은 주문으로 재시도"
          onClose={() => setConfirmRetry(false)}
        >
          <p className="text-sm leading-7">
            이미 체결됐다면 기존 결과를 보여줍니다. 아직 체결되지 않았다면
            같은 종목·방향·수량으로 현재 시세에 주문될 수 있습니다.
          </p>
          <p className="notice notice-warning">
            {item.intent.stockCode} ·{" "}
            {item.intent.side === "BUY" ? "매수" : "매도"}{" "}
            {item.intent.quantity}주
          </p>
          <div className="dialog-actions">
            <button className="button" onClick={() => setConfirmRetry(false)}>
              취소
            </button>
            <button
              className="button button-primary"
              onClick={() => void run(true)}
            >
              동일 주문 재시도
            </button>
          </div>
        </Dialog>
      )}
    </section>
  );
}
