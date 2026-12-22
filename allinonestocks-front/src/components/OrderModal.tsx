import OrderRecovery from "./OrderRecovery";
import { useState, useRef } from "react";
import { placeOrder } from "../api/orders";
import type { OrderRow } from "../types/trading";
import { money, errorMessage } from "../utils/format";
import Dialog from "./Dialog";
interface Props {
  onClose: () => void;
  stockCode: string;
  stockName: string;
  currentPrice: number;
  quantity: number;
  type: "BUY" | "SELL";
  canOrder: boolean;
  onFilled: (row: OrderRow) => void;
}
export default function OrderModal({
  onClose,
  stockCode,
  stockName,
  currentPrice,
  quantity,
  type,
  canOrder,
  onFilled,
}: Props) {
  const submitting = useRef(false);
  const [busy, setBusy] = useState(false),
    [error, setError] = useState("");
  const label = type === "BUY" ? "매수" : "매도";
  const total =
    Number.isSafeInteger(currentPrice) && Number.isSafeInteger(quantity)
      ? BigInt(currentPrice) * BigInt(quantity)
      : null;
  const submit = async () => {
    if (submitting.current || !canOrder) return;
    submitting.current = true;
    setBusy(true);
    setError("");
    try {
      const row = await placeOrder(type, stockCode, quantity);
      onFilled(row);
      onClose();
    } catch (e) {
      setError(errorMessage(e));
    } finally {
      submitting.current = false;
      setBusy(false);
    }
  };
  return (
    <Dialog title={`모의 ${label} 주문 확인`} onClose={onClose} busy={busy}>
      <span className={`badge ${type === "BUY" ? "badge-buy" : "badge-sell"}`}>
        {label}
      </span>
      <dl className="definition-list mt-5">
        <div>
          <dt>종목</dt>
          <dd>
            {stockName}
            <span className="stock-code">{stockCode}</span>
          </dd>
        </div>
        <div>
          <dt>주문 수량</dt>
          <dd>{money(quantity)}주</dd>
        </div>
        <div>
          <dt>현재 참고 가격</dt>
          <dd>{money(currentPrice)}원</dd>
        </div>
      </dl>
      <div className="order-total mt-5">
        <span>예상 주문 금액</span>
        <strong>{money(total)}원</strong>
      </div>
      <p className="notice">
        주문 확정 시점의 시세에 따라 체결 금액이 달라질 수 있습니다.
      </p>
      {!canOrder && !busy && !error && (
        <p className="notice notice-warning" role="status">
          시세 또는 주문 가능 상태가 바뀌었습니다. 닫은 뒤 상태를 다시 확인해
          주세요.
        </p>
      )}
      {error && (
        <OrderRecovery
          onConfirmed={(row) => {
            onFilled(row);
            onClose();
          }}
        />
      )}
      {error && (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      )}
      <div className="dialog-actions">
        <button className="button" disabled={busy} onClick={onClose}>
          취소
        </button>
        <button
          className={`button ${type === "BUY" ? "button-buy" : "button-sell"}`}
          disabled={busy || !canOrder || !!error}
          onClick={() => void submit()}
        >
          {busy ? "결과 확인 중..." : `${label} 주문 확정`}
        </button>
      </div>
    </Dialog>
  );
}
