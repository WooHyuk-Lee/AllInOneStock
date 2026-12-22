import type { RealTimeOrderBook } from "../types/stock";
export default function OrderBook({
  currentPrice,
  data,
  stale = false,
}: {
  currentPrice: number | null;
  data: RealTimeOrderBook | null;
  stale?: boolean;
}) {
  return (
    <section className="panel">
      <div className="section-heading">
        <h2>호가</h2>
        {data && <small>잔량 단위 · 주</small>}
      </div>
      {!data || stale ? (
        <p className="fine-print" role="status">
          {data
            ? "호가가 지연되었습니다. 최신 데이터를 기다립니다."
            : "호가 데이터 대기 중입니다."}
        </p>
      ) : (
        <>
          <table className="book-table">
            <thead>
              <tr>
                <th scope="col">매도 잔량</th>
                <th scope="col">호가 · 원</th>
                <th scope="col">매수 잔량</th>
              </tr>
            </thead>
            <tbody>
              {[...data.askLevels].reverse().map((level, i) => (
                <tr className="book-ask" key={`ask-${i}`}>
                  <td className="negative">
                    {Number(level.quantity).toLocaleString()}
                  </td>
                  <td className="font-semibold">
                    {Number(level.price).toLocaleString()}
                  </td>
                  <td>—</td>
                </tr>
              ))}
              <tr className="book-current">
                <td>현재가</td>
                <td>{currentPrice?.toLocaleString() ?? "—"}</td>
                <td>원</td>
              </tr>
              {data.bidLevels.map((level, i) => (
                <tr className="book-bid" key={`bid-${i}`}>
                  <td>—</td>
                  <td className="font-semibold">
                    {Number(level.price).toLocaleString()}
                  </td>
                  <td className="positive">
                    {Number(level.quantity).toLocaleString()}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </>
      )}
    </section>
  );
}
