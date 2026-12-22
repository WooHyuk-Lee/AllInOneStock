import { isAxiosError } from "axios";
import { useEffect, useState } from "react";
import { Link } from "react-router-dom";
import api from "../api/axios";
import MarketOverview from "../components/MarketOverview";
import Icon, { type IconName } from "../components/Icon";
import SearchModal, { type SymbolItem } from "../components/SearchModal";
import { usePortfolio } from "../hooks/usePortfolio";
import { useSession } from "../hooks/useSession";
import { useFavorites } from "../hooks/useFavorites";
import { money, portfolioTotals, signed, tone } from "../utils/format";
type Row = SymbolItem & { price?: string; rate?: string };

const previews: [string, string, IconName][] = [
  ["news", "경제 뉴스", "news"],
  ["macro", "거시경제", "macro"],
  ["risk", "시장 위험", "risk"],
];
function MiniChart({ code }: { code: string }) {
  const [points, setPoints] = useState("");
  useEffect(() => {
    const req = new AbortController();
    api
      .get("/market/chart", {
        params: { code, mode: "DEMO", interval: "1m", limit: 20 },
        signal: req.signal,
      })
      .then(({ data }) => {
        if (req.signal.aborted || data.code !== code || data.mode !== "DEMO")
          return;
        const closes: number[] = data.bars.map(
          (b: { close: number }) => b.close,
        );
        if (
          closes.length < 2 ||
          closes.some((v) => !Number.isFinite(v) || v <= 0)
        )
          return;
        const min = Math.min(...closes),
          range = Math.max(...closes) - min;
        setPoints(
          closes
            .map(
              (v, i) =>
                `${(i * 72) / (closes.length - 1)},${range ? 24 - ((v - min) * 22) / range : 13}`,
            )
            .join(" "),
        );
      })
      .catch(() => {});
    return () => req.abort();
  }, [code]);
  return points ? (
    <svg
      className="spark"
      role="img"
      aria-label="최근 합성 1분봉 종가"
      viewBox="0 0 74 28"
    >
      <polyline
        points={points}
        fill="none"
        stroke="currentColor"
        strokeWidth="2"
      />
    </svg>
  ) : (
    <span aria-label="추세 미조회">—</span>
  );
}
function Summary({
  cash,
  total,
  pnl,
  count,
  link,
  pnlLabel = "미실현 평가손익",
}: {
  cash: string | null;
  total: string | null;
  pnl: string | bigint | null;
  count: number | null;
  link: string;
  pnlLabel?: string;
}) {
  return (
    <section className="panel a-summary">
      {[
        ["총 평가자산", money(total)],
        [pnlLabel, signed(pnl)],
        ["주문 가능 현금", money(cash)],
        ["보유 종목", count === null ? "—" : count + "개"],
      ].map(([label, v]) => (
        <div key={label}>
          <small>{label}</small>
          <b className={label === pnlLabel ? tone(pnl) : undefined}>
            {v}
            {v !== "—" && label !== "보유 종목" ? "원" : ""}
          </b>
        </div>
      ))}
      <Link className="summary-link" to={link}>내 자산 <Icon name="chevron" /></Link>
    </section>
  );
}
function DemoSummary() {
  const { data } = usePortfolio();
  return (
    <Summary
      cash={data?.cash ?? null}
      total={data?.totalAssets ?? null}
      pnl={data ? portfolioTotals(data).pnl : null}
      count={data?.holdings.length ?? null}
      link="/mypage"
    />
  );
}
type PaperBalance = {
  cash: string;
  totalAssets: string | null;
  totalPnl: string | null;
  shares: number;
  mark: string | null;
  markStatus: string;
  totals?: { valuationStatus: string };
  positions?: { symbol: string; shares: number; mark: string | null; markStatus: string }[];
};
export default function MainPage({ paper }: { paper: boolean }) {
  const [rows, setRows] = useState<Row[]>([]),
    [error, setError] = useState(false),
    [loading, setLoading] = useState(true),
    [version, setVersion] = useState(0);
  const [filter, setFilter] = useState("전체"),
    [sector, setSector] = useState(false);
  const { favorites, entries, toggle, disabled, notice, loading: watchLoading, reload } = useFavorites(paper ? "PAPER" : "DEMO");
  useEffect(() => {
    const req = new AbortController();
    api
      .get<Row[]>(paper ? "/catalog/suggestions" : "/market/popular", { signal: req.signal })
      .then((r) => {
        setRows(r.data);
        setError(false);
      })
      .catch(() => {
        if (!req.signal.aborted) setError(true);
      })
      .finally(() => {
        if (!req.signal.aborted) setLoading(false);
      });
    return () => req.abort();
  }, [paper, version]);
  const token = useSession();
  const [accountNotice, setAccountNotice] = useState("");
  const [paperBalance, setPaperBalance] = useState<PaperBalance | null>(null);
  useEffect(() => {
    if (!paper || !token) return;
    const req = new AbortController();
    api
      .get<PaperBalance>("/paper/account", { signal: req.signal })
      .then(({ data }) => {
        if (!req.signal.aborted) { setPaperBalance(data); setAccountNotice(""); }
      })
      .catch((e) => {
        if (req.signal.aborted) return;
        setPaperBalance(null);
        setAccountNotice(isAxiosError(e) && e.response?.status === 404
          ? "아직 모의투자 계좌가 없습니다." : "계좌를 조회할 수 없습니다.");
      });
    return () => req.abort();
  }, [paper, token]);
  const stocks = rows,
    rate = (r: Row) => Number.parseFloat(r.rate ?? "");
  const watchView = paper && filter === "관심";
  const shown: Row[] = watchView ? entries : stocks.filter(
    (r) =>
      filter === "전체" ||
      (filter === "관심" && favorites.has(r.code)) ||
      (filter === "상승" && rate(r) > 0) ||
      (filter === "하락" && rate(r) < 0),
  );
  // Fetch only the UI module on navigation intent. Data loads when the detail route mounts.
  const warmDetail = () => {
    const module = paper ? import("./PaperPage") : import("./StockDetailPage");
    void module.catch(() => {});
  };
  return (
    <main id="content" className="page a-market">
      <h1 className="sr-only">주식 시장</h1>
      <SearchModal paper={paper} stocks={stocks} />
      {paper && accountNotice && <p className="notice" role="status">{accountNotice} <Link to="/mypage">내 계좌 확인</Link></p>}
      {paper && paperBalance?.totals?.valuationStatus === "INCOMPLETE" && <p className="notice">평가 시세가 없는 보유 종목이 있어 총자산과 총손익을 산정할 수 없습니다.</p>}
      {paper && paperBalance?.totals?.valuationStatus === "REFERENCE" && <p className="notice">아래 총자산과 평가손익에는 최근 관측한 참고 시세가 포함되어 있습니다.</p>}
      {paper && !token ? (
        <section className="panel guest-account"><Icon name="assets" /><div><strong>내 가상계좌</strong><p>로그인 후 보유 종목과 손익을 확인하세요.</p></div><Link className="button" to="/login" state={{returnTo:"/mypage"}}>계좌 확인</Link></section>
      ) : paper && !paperBalance ? (
        accountNotice ? null : <p className="notice" role="status">내 가상계좌를 확인하고 있습니다.</p>
      ) : paper ? (
        <Summary
          pnlLabel="총손익"
          cash={paperBalance?.cash ?? null}
          total={paperBalance?.totalAssets ?? null}
          pnl={paperBalance?.totalPnl ?? null}
          count={paperBalance ? paperBalance.positions?.filter(p => p.shares > 0).length ?? Number(paperBalance.shares > 0) : null}
          link="/mypage"
        />
      ) : (
        <DemoSummary />
      )}
      <div className="a-market-grid">
        <section className="panel">
          <div className="a-heading">
            <h2>
              <Icon name="market" />
              주식 시장
            </h2>
            {paper && <small>KRX</small>}
          </div>
          <div className="a-filters">
            {(paper && !stocks.some(r => Number.isFinite(rate(r))) ? ["전체", "관심"] : ["전체", "상승", "하락", "관심"]).map((v) => (
              <button
                key={v}
                aria-pressed={v === filter}
                onClick={() => setFilter(v)}
              >
                {v}
              </button>
            ))}
          </div>
          {(watchView ? watchLoading : loading) ? (
            <p role="status">종목을 불러오는 중입니다.</p>
          ) : error && !watchView ? (
            <div role="alert">
              종목 목록을 불러오지 못했습니다.{" "}
              <button
                onClick={() => {
                  setLoading(true);
                  setVersion((v) => v + 1);
                }}
              >
                재조회
              </button>
            </div>
          ) : (
            <div className="table-scroll">
              <table className="a-table">
                <thead>
                  <tr>
                    <th>종목명 / 코드</th>
                    <th>{paper ? "평가 기준가" : "현재가"}</th>
                    {paper ? <th>시장</th> : <><th>등락률</th><th className="trend">추세</th></>}
                    <th>관심</th>
                  </tr>
                </thead>
                <tbody>
                  {shown.map((row) => {
                    const position = paperBalance?.positions?.find(p => p.symbol === row.code && p.shares > 0);
                    return <tr key={row.code}>
                      <td>
                        <Link
                          className="symbol-link"
                          to={"/stock/" + row.code}
                          onPointerEnter={warmDetail}
                          onFocus={warmDetail}
                        >
                          <i aria-hidden="true">{row.name.slice(0, 1)}</i>
                          <span>
                            <b>{row.name}{"active" in row && row.active === false ? " · 비활성" : ""}</b>
                            <small>{row.code}</small>
                          </span>
                        </Link>
                      </td>
                      <td>
                        {paper
                          ? position?.mark != null
                            ? <>{money(position.mark)}원{position.markStatus.startsWith("REFERENCE") && <small className="basis-note">참고 평가</small>}</>
                            : <span aria-label="평가 기준가 없음">—</span>
                          : row.price
                            ? row.price + "원"
                            : "미조회"}
                      </td>
                      {paper ? <td>{row.market ?? "—"}</td> : <><td
                        className={
                          rate(row) > 0
                            ? "positive"
                            : rate(row) < 0
                              ? "negative"
                              : ""
                        }
                      >
                        {row.rate
                          ? (rate(row) > 0
                              ? "▲ "
                              : rate(row) < 0
                                ? "▼ "
                                : "— ") + row.rate
                          : "—"}
                      </td>
                      <td className="trend">
                        <MiniChart code={row.code} />
                      </td></>}
                      <td>
                        <button
                          aria-label={row.name + " 관심 종목"}
                          aria-pressed={favorites.has(row.code)}
                          disabled={disabled}
                          onClick={() => toggle(row.code)}
                        >
                          {favorites.has(row.code) ? "★" : "☆"}
                        </button>
                      </td>
                    </tr>;
                  })}
                </tbody>
              </table>
              {!shown.length && !(watchView && notice) && (
                <p className="empty-state">{watchView ? (token ? "저장한 관심 종목이 없습니다." : "로그인하면 관심 종목을 확인할 수 있습니다.") : paper && !stocks.length ? <>종목 목록 준비 중입니다. <Link to="/stock/005930">삼성전자 보기</Link></> : "표시할 종목이 없습니다."}</p>
              )}
            </div>
          )}
          {notice && <p role="alert">{notice} <button onClick={reload}>다시 조회</button></p>}
          <p className="fine-print">
            {paper ? "평가 기준가는 보유 종목에만 표시됩니다." : "관심 종목은 현재 탭과 계정에만 저장됩니다."}
          </p>
        </section>
        <section className="panel">
          <div className="a-heading">
            <h2>
              <Icon name="marketStatus" />
              시장 현황
            </h2>
          </div>
          <div className="a-seg">
            {["주요 지수", "업종"].map((v, i) => (
              <button
                key={v}
                aria-pressed={sector === !!i}
                onClick={() => setSector(!!i)}
              >
                {v}
              </button>
            ))}
          </div>
          {paper ? <MarketOverview sector={sector}/> : <div className="market-unavailable" role="status">
            <span className="unconnected-dot" aria-hidden="true" />
            <div>
              <strong>
                {sector ? "업종 등락률" : "코스피 · 코스닥 · 코스피200"}
              </strong>
              <p>시세 공급 미연결</p>
            </div>
          </div>}
        </section>
        <section className="panel">
          <div className="a-heading">
            <h2>
              <Icon name="insights" />
              경제 인사이트
            </h2>
          </div>
          {previews.map(([id, name, icon]) => (
            <Link
              className="insight-preview"
              key={id}
              to={"/insights?tab=" + id}
            >
              <i>
                <Icon name={icon} />
              </i>
              <b>{name}</b>
              <Icon name="chevron" />
            </Link>
          ))}
        </section>
      </div>
    </main>
  );
}
