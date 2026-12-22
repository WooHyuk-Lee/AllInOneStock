import { useEffect, useState } from "react";
import { Link } from "react-router-dom";
import api from "../api/axios";
import { getToken } from "../api/auth";
import { useSession } from "../hooks/useSession";
import type { OrderRow } from "../types/trading";
import { money } from "../utils/format";
import Dialog from "../components/Dialog";
export default function OrderHistory() {
  const token = useSession();
  const [type, setType] = useState(""),
    [version, refresh] = useState(0);
  const [before, setBefore] = useState<number | null>(null),
    [next, setNext] = useState<number | null>(null);
  const [rows, setRows] = useState<OrderRow[]>([]),
    [busy, setBusy] = useState(true),
    [error, setError] = useState("");
  const [selected, setSelected] = useState<OrderRow | null>(null);
  function reset(filter = type) {
    setType(filter);
    setRows([]);
    setBefore(null);
    setNext(null);
    setSelected(null);
    setBusy(true);
    refresh((v) => v + 1);
  }
  useEffect(() => {
    if (!token) return;
    const request = new AbortController();
    api
      .get<{ content: OrderRow[]; nextBeforeId: number | null }>(
        "/orders/cursor",
        {
          params: {
            type: type || undefined,
            size: 20,
            beforeId: before ?? undefined,
          },
          signal: request.signal,
        },
      )
      .then(({ data }) => {
        if (request.signal.aborted || getToken() !== token) return;
        setRows((prior) =>
          before === null ? data.content : [...prior, ...data.content],
        );
        setNext(data.nextBeforeId);
        setError("");
      })
      .catch(() => {
        if (!request.signal.aborted)
          setError("거래 내역을 불러오지 못했습니다.");
      })
      .finally(() => {
        if (!request.signal.aborted) setBusy(false);
      });
    return () => request.abort();
  }, [token, type, version, before]);
  return (
    <main id="content" className="page">
      <div className="page-heading">
        <h1>거래 내역</h1>
        <button
          className="button"
          disabled={!token || busy}
          onClick={() => reset()}
        >
          새로 조회
        </button>
      </div>
      {!token ? (
        <div className="empty-state">
          <strong>로그인이 필요합니다</strong>
          <p>내 계좌의 주문만 확인할 수 있습니다.</p>
          <Link className="button button-primary" to="/login">
            로그인하기
          </Link>
        </div>
      ) : (
        <>
          <div className="toolbar">
            <div className="segment" aria-label="매매 구분">
              {[
                ["", "전체"],
                ["BUY", "매수"],
                ["SELL", "매도"],
              ].map(([value, label]) => (
                <button
                  key={value}
                  aria-pressed={type === value}
                  onClick={() => reset(value)}
                >
                  {label}
                </button>
              ))}
            </div>
            <span className="ml-auto text-xs text-slate-500">
              {rows.length}건 표시 · 최신 체결순
            </span>
          </div>
          {busy && !rows.length ? (
            <div className="empty-state" role="status">
              주문 내역을 불러오는 중입니다.
            </div>
          ) : error ? (
            <p className="notice notice-error" role="alert">
              {error}
            </p>
          ) : rows.length ? (
            <div
              className="table-scroll"
              tabIndex={0}
              role="region"
              aria-label="주문 내역 표, 작은 화면에서는 가로 스크롤"
            >
              <table className="data-table trade-list">
                <thead>
                  <tr>
                    {[
                      "종목 / 주문",
                      "구분",
                      "체결 수량",
                      "체결가",
                      "거래금액",
                      "체결일시",
                      "상태",
                      "상세",
                    ].map((t) => (
                      <th scope="col" key={t}>
                        {t}
                      </th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {rows.map((o) => (
                    <tr key={o.id}>
                      <td>
                        <Link
                          className="stock-name"
                          to={`/stock/${o.stockCode}`}
                        >
                          {o.stockName}
                        </Link>
                        <span className="stock-code">
                          {o.stockCode} · #{o.id}
                        </span>
                      </td>
                      <td>
                        <span
                          className={`badge ${o.type === "BUY" ? "badge-buy" : "badge-sell"}`}
                        >
                          {o.type === "BUY" ? "매수" : "매도"}
                        </span>
                      </td>
                      <td>{money(o.quantity)}주</td>
                      <td>{money(o.price)}원</td>
                      <td className="font-semibold">
                        {money(o.totalAmount)}원
                      </td>
                      <td>{o.executedAt?.replace("T", " ") || "기록 없음"}</td>
                      <td>
                        <span className="badge badge-success">
                          {o.status === "FILLED" ? "체결 완료" : o.status}
                        </span>
                      </td>
                      <td>
                        <button
                          className="button button-quiet"
                          aria-label={`주문 ${o.id} 상세 보기`}
                          onClick={() => setSelected(o)}
                        >
                          보기
                        </button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          ) : (
            <div className="empty-state">
              <strong>
                {type
                  ? "선택한 유형의 주문이 없습니다"
                  : "아직 주문 내역이 없습니다"}
              </strong>
              <p>확정된 주문은 이곳에 저장됩니다.</p>
              <Link className="button" to="/main">
                종목 둘러보기
              </Link>
            </div>
          )}
          <div className="pagination">
            {next != null && (
              <button
                className="button"
                disabled={busy}
                onClick={() => {
                  setBusy(true);
                  if (before === next) refresh((v) => v + 1);
                  else setBefore(next);
                }}
              >
                {busy ? "조회 중" : "더 보기"}
              </button>
            )}
          </div>
        </>
      )}
      {selected && token && (
        <Dialog
          title={`주문 #${selected.id} 상세`}
          onClose={() => setSelected(null)}
        >
          <dl className="definition-list">
            {[
              ["종목", `${selected.stockName} (${selected.stockCode})`],
              ["매매 구분", selected.type === "BUY" ? "매수" : "매도"],
              ["체결 수량", `${money(selected.quantity)}주`],
              ["최종 체결가", `${money(selected.price)}원`],
              ["확정 거래금액", `${money(selected.totalAmount)}원`],
              [
                "체결일시",
                selected.executedAt?.replace("T", " ") || "기록 없음",
              ],
              [
                "상태",
                selected.status === "FILLED" ? "체결 완료" : selected.status,
              ],
            ].map(([label, value]) => (
              <div key={label}>
                <dt>{label}</dt>
                <dd>{value}</dd>
              </div>
            ))}
          </dl>
          <div className="dialog-actions">
            <button
              className="button button-primary"
              onClick={() => setSelected(null)}
            >
              확인
            </button>
          </div>
        </Dialog>
      )}
    </main>
  );
}
