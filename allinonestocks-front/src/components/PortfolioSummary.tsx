import type { Portfolio } from "../types/trading";
import { money, signed, tone, portfolioTotals } from "../utils/format";
export default function PortfolioSummary({ data, hideTotal=false }: { data: Portfolio; hideTotal?: boolean }) {
  const { pnl, percent } = portfolioTotals(data);
  return (
    <>
      <div className="summary-grid">
        {!hideTotal && <div className="metric metric-feature">
          <span>총자산</span>
          <strong>
            {money(data.totalAssets)}
            {data.totalAssets != null && <small>원</small>}
          </strong>
          <p>
            {data.complete
              ? "가용 현금 + 보유 주식 평가액"
              : "일부 종목 평가 불가 · 합계 미확정"}
          </p>
        </div>}
        <div className="metric">
          <span>가용 현금</span>
          <strong>
            {money(data.cash)}
            <small>원</small>
          </strong>
        </div>
        <div className="metric">
          <span>보유 주식 평가액</span>
          <strong>
            {money(data.stockValue)}
            {data.stockValue != null && <small>원</small>}
          </strong>
        </div>
        <div className="metric">
          <span>미실현 평가손익</span>
          <strong className={tone(pnl)}>
            {signed(pnl)}
            {pnl != null && <small>원</small>}
          </strong>
          <p>
            미실현 수익률 <b className={tone(pnl)}>{percent ?? "—"}</b>
          </p>
        </div>
      </div>
      {!data.complete && (
        <p className="notice notice-warning" role="status">
          일부 종목의 시세가 만료되었거나 평가할 수 없습니다. 전체
          평가액·총자산·손익 합계는 확정하지 않습니다.
        </p>
      )}
    </>
  );
}
