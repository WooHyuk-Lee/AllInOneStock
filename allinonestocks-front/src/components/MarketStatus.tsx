import { useEffect, useState } from "react";
import api from "../api/axios";
export default function MarketStatus() {
  const [status, setStatus] = useState<{
    mode: string;
    connection: string;
    liveOrdersEnabled: boolean;
  } | null>(null);
  useEffect(() => {
    let active = true;
    const refresh = () =>
      api
        .get("/stocks/market-status")
        .then((r) => {
          if (active) setStatus(r.data);
        })
        .catch(() => {
          if (active) setStatus(null);
        });
    void refresh();
    const timer = setInterval(refresh, 3000);
    return () => {
      active = false;
      clearInterval(timer);
    };
  }, []);
  const connected =
    status && ["DEMO_RUNNING", "CONNECTED"].includes(status.connection);
  return (
    <div className="market-strip" role="status">
      <div>
        <span
          className={`badge ${status?.mode === "DEMO" ? "badge-demo" : "badge-warning"}`}
        >
          {status?.mode || "상태 확인 중"}
        </span>
        <span>
          {status?.mode === "DEMO"
            ? "가상 시세 · 모의 투자 전용"
            : "실시간 시세 기반 모의 투자"}
        </span>
        <span>
          ·{" "}
          {status
            ? connected
              ? (status.mode === "DEMO" ? "DEMO 실행 중" : "외부 연결 확인됨")
              : "연결 확인 필요"
            : "서버 연결 확인 중"}
        </span>
        {status?.mode === "LIVE" && !status.liveOrdersEnabled && (
          <b>LIVE 신규 주문 중지</b>
        )}
        <span className="market-note">
          실제 자금과 증권을 거래하지 않습니다
        </span>
      </div>
    </div>
  );
}
