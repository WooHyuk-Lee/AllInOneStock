import Allocation from "../components/Allocation";
import { Link } from "react-router-dom";
import { usePortfolio } from "../hooks/usePortfolio";
import PortfolioSummary from "../components/PortfolioSummary";
import { money, signed, tone } from "../utils/format";
export default function MyPage() {
  const { data, error, loading, loggedIn, reload } = usePortfolio();
  return (
    <main id="content" className="page">
      <div className="page-heading">
        <h1>내 자산</h1>
        <button className="button" onClick={reload} disabled={!loggedIn}>
          새로 조회
        </button>
      </div>
      {!loggedIn ? (
        <div className="empty-state">
          <strong>로그인이 필요합니다</strong>
          <p>새로고침 후에는 다시 로그인해 주세요. 자산은 계좌에 보관됩니다.</p>
          <Link className="button button-primary" to="/login">
            로그인하기
          </Link>
        </div>
      ) : loading ? (
        <div className="empty-state" role="status">
          자산을 불러오는 중입니다.
        </div>
      ) : error ? (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      ) : (
        data && (
          <>
            <div className="section-heading">
              <h2>{data.nickname}님의 가상 계좌</h2>
            </div>
            <div className="asset-grid">
              <section className="panel asset-primary">
                <p>총 평가자산</p>
                <strong>
                  {data.totalAssets === null
                    ? "평가 불가"
                    : money(data.totalAssets) + "원"}
                </strong>
                <Allocation
                  cash={data.cash}
                  total={data.totalAssets}
                  stock={data.stockValue}
                />
                <p className="fine-print">실현손익 미제공</p>
              </section>
              <PortfolioSummary data={data} hideTotal />
            </div>
            <section className="section">
              <div className="section-heading">
                <h2>
                  보유 종목{" "}
                  <span className="text-slate-500 text-sm">
                    {data.holdings.filter((h) => h.quantity > 0).length}
                  </span>
                </h2>
                <Link to="/orders">주문 내역 보기 →</Link>
              </div>
              {data.holdings.length ? (
                <div
                  className="table-scroll"
                  tabIndex={0}
                  role="region"
                  aria-label="보유 종목 표, 작은 화면에서는 가로 스크롤"
                >
                  <table className="data-table">
                    <thead>
                      <tr>
                        {[
                          "종목",
                          "보유 수량",
                          "평균매입가",
                          "평가 가격",
                          "평가액",
                          "미실현손익",
                          "수익률",
                        ].map((t) => (
                          <th scope="col" key={t}>
                            {t}
                          </th>
                        ))}
                      </tr>
                    </thead>
                    <tbody>
                      {data.holdings.map((h) => (
                        <tr key={h.stockCode}>
                          <td>
                            <Link
                              className="stock-name"
                              to={`/stock/${h.stockCode}`}
                            >
                              {h.stockName}
                            </Link>
                            <span className="stock-code">{h.stockCode}</span>
                          </td>
                          <td>{money(h.quantity)}주</td>
                          <td>{money(h.avgPrice)}원</td>
                          <td>
                            {money(h.currentPrice)}
                            {h.currentPrice != null && "원"}
                            {h.valuationStatus !== "AVAILABLE" && (
                              <div className="status-warning">
                                {h.valuationStatus === "EMPTY" ? "보유 없음" :
                                  h.valuationStatus === "INVALID_DATA" ? "시세 확인 필요" : "평가 불가"}
                              </div>
                            )}
                          </td>
                          <td>
                            {money(h.value)}
                            {h.value != null && "원"}
                          </td>
                          <td className={tone(h.unrealizedPnl)}>
                            {signed(h.unrealizedPnl)}
                            {h.unrealizedPnl != null && "원"}
                          </td>
                          <td className={tone(h.unrealizedPnl)}>
                            {h.returnPercent == null
                              ? "—"
                              : (Number(h.returnPercent) > 0 ? "+" : "") +
                                h.returnPercent +
                                "%"}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              ) : (
                <div className="empty-state">
                  <strong>아직 보유한 주식이 없습니다</strong>
                  <p>종목을 살펴보고 첫 모의 주문을 시작해 보세요.</p>
                  <Link className="button" to="/main">
                    종목 둘러보기
                  </Link>
                </div>
              )}
            </section>
            <p className="fine-print">
              미실현손익은 매도 전 평가액 기준이며 평균매입가의 원 단위 절삭으로 차이가 날 수 있습니다.
            </p>
          </>
        )
      )}
    </main>
  );
}
