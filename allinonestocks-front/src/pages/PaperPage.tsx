import { displayTime } from "../utils/displayTime";
import CatalogMarketDetail, {type MarketStatus} from "../components/CatalogMarketDetail";
import DailyQuoteFacts, {
  type DailyFacts,
} from "../components/DailyQuoteFacts";
import PaperLiveChart from "../components/PaperLiveChart";
import Allocation from "../components/Allocation";
import { useEffect, useRef, useState } from "react";
import { Link, useParams } from "react-router-dom";
import { isAxiosError } from "axios";
import api from "../api/axios";
import { getToken } from "../api/auth";
import {
  clearIntent,
  pending,
  rememberIntent,
  type Intent,
} from "../api/orders";
import { useSession } from "../hooks/useSession";
import { money, signed, tone } from "../utils/format";
import { estimatedGross, paperAverage, paperQuantity, type PaperSide } from "../utils/paper";
import Dialog from "../components/Dialog";
import Ownership from "../components/Ownership";
import { useFavorites } from "../hooks/useFavorites";
import PriceChart from "../components/PriceChart";
import type { ChartQuote } from "../utils/chart";

type Position = {
  symbol: string; name: string | null; shares: number; cost: string; average: string | null;
  realized: string; mark: string | null; markTime: number | null; markStatus: string;
  stockValue: string | null; unrealized: string | null; returnPercent: string | null;
};
type Account = {
  positions: Position[];
  totals: { cost: string; realized: string; stockValue: string | null; unrealized: string | null; valuationStatus: string };
  id: string;
  symbol: string;
  initialCapital: string;
  cash: string;
  shares: number;
  cost: string;
  average: string | null;
  realized: string;
  mark: string | null;
  markTime: number | null;
  markStatus: string;
  source: string;
  stockValue: string | null;
  unrealized: string | null;
  totalAssets: string | null;
  totalPnl: string | null;
  returnPercent: string | null;
};
type Policy = "STRICT_MARKET" | "QUOTE_SIMULATION";
const policyName = (value?: Policy | null) =>
  value === "QUOTE_SIMULATION"
    ? "호가 참조"
    : value === "STRICT_MARKET"
      ? "엄격한 시장 상태 확인"
      : "기존 기록 · 정책 미분류";
type Quote = {
  policy: Policy;
  facts: { phase: string; halt: string; vi: string };
  source: string;
  available: boolean;
  decision: string;
  observedAt: number;
  candidate: {
    price: number | null;
    availableQuantity: number | null;
    environment: string | null;
    generation: string | null;
    reason: string;
    session: string;
    receivedAt: number | null;
  };
};
type Fill = {
  symbol: string;
  policy: Policy | null;
  id: number;
  side: PaperSide;
  quantity: number;
  price: string;
  gross: string;
  executedAt: number;
};
const when = (time: number) => displayTime(time, "trade");
const label = (side: PaperSide) => (side === "BUY" ? "매수" : "매도");
const sessionLabels: Record<string, string> = {
  CONTINUOUS: "접속매매", PRE_OPEN: "개장 전", OPENING_AUCTION: "시가 단일가",
  CLOSING_AUCTION: "종가 단일가", CLOSED: "장 마감", HOLIDAY: "휴장", UNKNOWN_DAY: "장 상태 미확인",
};
const markLabels: Record<string, string> = {
  REFERENCE_DISCONNECTED: "연결 끊김 · 마지막 체결가 기준",
  REFERENCE_AFTER_CLOSE: "장 마감 · 마지막 체결가 기준 (종가 미확인)",
  REFERENCE_LAST: "마지막 체결가 기준", UNAVAILABLE: "평가 불가",
  STALE: "평가 시세 지연", CLOSED: "장 마감", DISCONNECTED: "연결 끊김",
};
function markNotice(status: string) {
  return status === "OBSERVED" ? null : markLabels[status] ?? "평가 기준 미확인";
}
function priceNotice(position: Position | undefined, mark: {price: number | null; time: number | null}, quote?: Quote) {
  const closed = quote?.candidate.session === "CLOSED";
  if (position) {
    if (closed && position.markStatus === "REFERENCE_AFTER_CLOSE") return "마지막 체결가 기준 (종가 미확인)";
    return markNotice(position.markStatus);
  }
  if (mark.price == null) return null;
  if (closed) return "마지막 시세 기준 (종가 미확인)";
  if (!mark.time || !quote || quote.observedAt - mark.time > 20000 ||
      quote.decision === "DISCONNECTED" || quote.decision === "STALE") return "마지막 시세 기준";
  return null;
}
const reasons: Record<string, string> = {
  AVAILABLE: "가상 주문 가능",
  OFF: "현재 주문 불가",
  PAPER_NOT_AUTHORIZED: "현재 주문 불가",
  STALE: "시세 지연 · 주문 불가",
  DISCONNECTED: "연결 끊김 · 주문 불가",
  UNACKNOWLEDGED: "시세 연결 대기",
  STATUS_UNACKNOWLEDGED: "장 상태 확인 중",
  RESTRICTION_UNVERIFIED: "거래 제한 여부 미확인",
  RESTRICTION_REVIEW: "거래 제한 해제 확인 중",
  PROVIDER_BUDGET_BLOCKED: "시세 조회 제한 · 주문 불가",
  MULTI_ORDER_LIMIT: "가상계좌 주문 한도 초과",
  SESSION_UNVERIFIED: "시장 상태 확인 필요",
  AUCTION: "단일가 매매 · 주문 불가",
  RESTART_UNVERIFIED: "장 상태 확인 중",
  STATUS_EXPIRED: "장 상태 미확인",
  SCHEDULE_CONFLICT: "개장 일정 불일치",
  CHECK_PENDING: "거래일 확인 중",
  SCHEDULE_UNVERIFIED: "거래일 미확인",
  HOLIDAY: "휴장일",
  OPENING_AUCTION: "시가 단일가",
  CLOSING_AUCTION: "종가 단일가",
  UNKNOWN: "시장 상태 미확인",
  UNKNOWN_HALT: "거래정지 여부 미확인",
  GENERATION: "시세 재연결 중 · 주문 불가",
  FUTURE: "시세 확인 필요 · 주문 불가",
  UNKNOWN_DAY: "거래일 미확인",
  HALTED: "거래정지",
  VI: "VI 발동",
  MARKET_CLOSED: "현재 주문 불가",
  NO_DATA: "시세 대기",
  GATE_B_ORDER_LIMIT: "승인된 가상계좌에서 방향별 1주 1회만 가능합니다.",
  INSUFFICIENT_QUOTE_SIZE: "최우선 호가 잔량 부족",
  INVALID_REQUEST: "현금·보유 수량·입력값을 확인해 주세요.",
};

function CatalogDetail({ code,marketStatus }: { code: string;marketStatus:MarketStatus|null }) {
  const watch = useFavorites("PAPER");
  const [row,setRow] = useState<{name:string;market:string;product:string;active:boolean} | null>(null);
  const [message,setMessage] = useState("종목 정보를 불러오는 중입니다.");
  useEffect(() => {
    const req = new AbortController();
    api.get("/catalog/symbols/" + encodeURIComponent(code), {signal:req.signal})
      .then(({data}) => { if (!req.signal.aborted && data.code === code) setRow(data); })
      .catch(e => { if (!req.signal.aborted) setMessage(isAxiosError(e) && e.response?.status === 404 ? "등록되지 않은 종목 코드입니다." : "종목 정보를 조회할 수 없습니다."); });
    return () => req.abort();
  },[code]);
  return <main className="page panel" id="content">
    <h1>{row?.name ?? code}</h1>
    {row && <button aria-label="관심 종목" aria-pressed={watch.favorites.has(code)} disabled={watch.disabled || (!row.active && !watch.favorites.has(code))} onClick={() => void watch.toggle(code)}>{watch.favorites.has(code) ? "★" : "☆"} 관심</button>}
    {watch.notice && <p role="alert">{watch.notice} <button onClick={watch.reload}>다시 조회</button></p>}
    {row ? <><p>{code} · {row.market} · {row.product === "COMMON" ? "보통주" : row.product}</p>
      {marketStatus ? <CatalogMarketDetail key={code} status={marketStatus}/> : <p role="status">시세 지원 상태 미확인</p>}
      <p className="notice">조회 전용 종목으로 가상 주문이 불가합니다.</p></> : <p role="status">{message}</p>}
    <Link to="/main">주식 시장으로 이동</Link>
  </main>;
}

type View = "detail" | "assets" | "history";
export default function PaperPage({ view, source }: { view: View; source: string }) {
  const token = useSession(),
    { stockCode } = useParams();
  const [lookup,setLookup]=useState<{code:string; status:MarketStatus|null}|null>(null);
  useEffect(()=>{
    if(view!=="detail" || !stockCode)return;
    const req=new AbortController();
    api.get("/catalog/symbols/"+encodeURIComponent(stockCode)+"/market/status",{signal:req.signal}).then(({data})=>{
      if(!req.signal.aborted) setLookup({code:stockCode,status:data.code===stockCode ? data : null});
    }).catch(()=>{if(!req.signal.aborted) setLookup({code:stockCode,status:null});});
    return ()=>req.abort();
  },[view,stockCode]);
  if (view === "detail" && stockCode && lookup?.code !== stockCode)
    return <main id="content" className="page panel" role="status">종목의 시세 및 주문 지원 상태를 확인하고 있습니다.</main>;
  const current=lookup?.code===stockCode ? lookup?.status ?? null : null;
  if (stockCode && (stockCode !== "005930" || current?.multiSymbol) && current?.financialAuthority !== true)
    return <CatalogDetail key={stockCode} code={stockCode} marketStatus={current} />;
  return token || view === "detail" ? (
    <Workspace marketStatus={current} code={stockCode ?? "005930"} key={String(token) + view + (stockCode ?? "")} token={token} source={source} view={view} />
  ) : (
    <main id="content" className="page panel">
      <h1 className="a-heading">{view === "assets" ? "내 자산" : "거래 내역"}</h1>
      <Link className="button button-primary" to="/login" state={{returnTo:view === "assets" ? "/mypage" : "/orders" + location.search}}>
        로그인 후 계좌 확인
      </Link>
    </main>
  );
}
function Workspace({ token, view, source, code, marketStatus }: { marketStatus: MarketStatus | null; code: string; token: string | null; view: View; source: string }) {
  const [supportedName, setSupportedName] = useState(code === "005930" ? "삼성전자" : code);
  useEffect(() => {
    const req = new AbortController();
    api.get("/catalog/symbols/" + encodeURIComponent(code), { signal: req.signal }).then(({data}) => {
      if (!req.signal.aborted && data.code === code && typeof data.name === "string") setSupportedName(data.name);
    }).catch(() => { /* The separately configured single-symbol workspace also works before initial import. */ });
    return () => req.abort();
  }, [code]);
  const [issueDialog, setIssueDialog] = useState(false);
  const [publicMark, setPublicMark] = useState<{price: number | null; time: number | null}>({price: null, time: null});
  const [daily, setDaily] = useState<DailyFacts | null>(null);
  const [confirm, setConfirm] = useState(false),
    [sheet, setSheet] = useState(false),
    [filter, setFilter] = useState(""),
    [selected, setSelected] = useState<Fill | null>(null),
    [history, setHistory] = useState(false);
  const { favorites, toggle, disabled: watchDisabled, notice: watchNotice, reload } = useFavorites("PAPER");
  const [account, setAccount] = useState<Account | null>(null),
    [missing, setMissing] = useState(false);
  const [quotes, setQuotes] = useState<[Quote, Quote] | null>(null),
    [rows, setRows] = useState<Fill[]>([]),
    [cursors, setCursors] = useState<string[]>([""]),
    [nextCursor, setNextCursor] = useState<string | null>(null),
    [historySymbol,setHistorySymbol] = useState(() => new URLSearchParams(location.search).get("symbol") ?? ""),
    [from,setFrom] = useState(""), [to,setTo] = useState(""),
    [historyStatus,setHistoryStatus] = useState("불러오는 중");
  const cursor = cursors[cursors.length-1];
  function resetSearch() {
    setRows([]); setNextCursor(null); setCursors([""]); setSelected(null); setHistoryStatus("불러오는 중");
  }
  const [side, setSide] = useState<PaperSide>("BUY"),
    [amount, setAmount] = useState("1"),
    [busy, setBusy] = useState(false);
  const [message, setMessage] = useState(""),
    [error, setError] = useState(""),
    [refresh, setRefresh] = useState(0);
  const listener = useRef<(q: ChartQuote) => void>(() => {});
  const [intent, setIntent] = useState<Intent | null>(null);
  useEffect(() => {
    let active = true;
    const abort = new AbortController();
    let timer: ReturnType<typeof setTimeout>;
    const opts = { signal: abort.signal };
    async function marketState() {
      const {data} = await api.get<{symbol: string; mark: number | null; markTime: number | null; buy: Quote; sell: Quote}>(
        "/service/market", { ...opts, params: {symbol: code} });
      if (data.symbol !== code || data.buy.source !== source || data.sell.source !== source)
        throw Error("시세 출처 불일치");
      if (!active) return;
      setPublicMark({price: data.mark, time: data.markTime});
      setQuotes([data.buy, data.sell]);
    }
    async function accountState() {
      if (!token) return;
      const response = await api.get<Account>("/paper/account", opts).catch((e) => {
        if (isAxiosError(e) && e.response?.status === 404) return null;
        throw e;
      });
      const a = response?.data ?? null;
      if (!active) return;
      setMissing(!a);
      setAccount(a);

      setIntent(a ? pending("paper:" + a.id) : null);
    }
    const update = async () => {
      const [marketResult, accountResult] = await Promise.allSettled([marketState(), accountState()]);
      if (!active) return;
      const notices: string[] = [];
      if (marketResult.status === "rejected") {
        setQuotes(null);
        setPublicMark({price: null, time: null});
        notices.push("시세 조회 장애 · 주문 가능 여부 미확인");
      }
      if (accountResult.status === "rejected") {
        setMissing(false);
        setAccount(null);
        setRows([]);
        setIssueDialog(false);
        setConfirm(false);
        notices.push("계좌 조회 장애 · 신규 주문 중지");
      }
      setError(notices.join(" / "));
      timer = setTimeout(() => void update(), 2000);
    };
    void update();
    return () => {
      active = false;
      abort.abort();
      clearTimeout(timer);
    };
  }, [refresh, view, token, source, code]);
  const accountId = account?.id;
  useEffect(() => {
    if (view !== "history" || !accountId || !token) return;
    const req = new AbortController();
    setRows([]); setNextCursor(null); setSelected(null);
    if ((historySymbol && !/^[0-9]{6}$/.test(historySymbol)) || (from && to && from > to)) {
      setHistoryStatus("6자리 종목 코드와 기간을 확인해 주세요."); return;
    }
    setHistoryStatus("거래 내역을 불러오는 중입니다.");
    api.get<{items: Fill[]; nextCursor: string | null}>("/paper/accounts/"+accountId+"/orders/search", {
      params: {symbol: historySymbol || undefined, side: filter || undefined, from: from || undefined, to: to || undefined, cursor: cursor || undefined},
      signal: req.signal
    }).then(({data}) => {
      if (!req.signal.aborted && getToken() === token) {
        setRows(data.items); setNextCursor(data.nextCursor); setHistoryStatus(data.items.length ? "" : "조건에 맞는 체결이 없습니다.");
      }
    }).catch(() => { if (!req.signal.aborted) setHistoryStatus("거래 내역을 조회할 수 없습니다."); });
    return () => req.abort();
  }, [accountId, view, token, historySymbol, filter, from, to, cursor, refresh]);
  const position = account?.positions.find(item => item.symbol === code);
  const held = account ? (position?.shares ?? 0) : null;
  const q = quotes?.[side === "BUY" ? 0 : 1],
    qty = paperQuantity(amount);
  const run = async (action: () => Promise<string>) => {
    setBusy(true);
    setMessage("");
    try {
      setMessage(await action());
      setConfirm(false);
    } catch (e) {
      const code = isAxiosError(e) ? e.response?.data?.code : null;
      setMessage(
        reasons[code] ??
          (e instanceof Error && !isAxiosError(e)
            ? e.message
            : "처리 상태를 확인해 주세요."),
      );
    } finally {
      if (account) setIntent(pending("paper:" + account.id));
      setBusy(false);
      setRefresh((n) => n + 1);
    }
  };
  async function transact(recover: boolean, lookupOnly = false) {
    if (!account) throw Error("계좌를 확인해 주세요.");
    const scope = "paper:" + account.id,
      path = "/paper/accounts/" + account.id + "/orders";
    return navigator.locks.request(scope, async () => {
      if (getToken() !== token) throw Error("재로그인이 필요합니다.");
      let p = pending(scope);
      if (recover) {
        if (!p) throw Error("복구할 주문이 없습니다.");
        const found = await api.get<{ outcome: string; order: Fill | null }>(
          path + "/by-key",
          { params: { key: p.key } },
        );
        if (found.data.order) {
          clearIntent(scope);
          return "기존 체결 확인 · " + found.data.order.symbol + " · 주문 " + found.data.order.id;
        }
        if (lookupOnly)
          return "아직 체결 기록이 없습니다. 기존 주문을 다시 조회하거나 재시도하세요.";
      } else {
        if (p || !qty || q?.available !== true)
          throw Error("주문 가능 상태를 다시 확인해 주세요.");
        p = {
          key: crypto.randomUUID(),
          stockCode: code,
          side,
          quantity: qty,
          createdAt: Date.now(),
        };
        rememberIntent(scope, p);
        setIntent(p);
      }
      if (getToken() !== token) throw Error("계정이 변경되었습니다.");
      try {
        const result = await api.post<Fill>(
          path,
          { symbol: p.stockCode, side: p.side, quantity: p.quantity },
          {
            headers: {
              "Idempotency-Key": p.key,
              Authorization: "Bearer " + token,
            },
          },
        );
        clearIntent(scope);
        return (
          label(result.data.side) +
          " 체결 · " +
          result.data.quantity +
          "주 · 체결가 " +
          money(result.data.price) + "원"
        );
      } catch (e) {
        if (
          !recover &&
          isAxiosError(e) &&
          [400, 422].includes(e.response?.status ?? 0)
        )
          clearIntent(scope);
        throw e;
      }
    });
  }
  const synthetic = source === "SYNTHETIC";
  const markWarning = priceNotice(position, publicMark, q);
  const decisionText =
    q?.policy === "QUOTE_SIMULATION" &&
    q.decision === "VI" &&
    q.facts.vi === "UNKNOWN"
      ? "VI 해제 확인 중 · 주문 불가"
      : q?.available !== true && q?.decision === "AVAILABLE"
        ? "주문 가능 여부 미확인"
        : (reasons[q?.decision ?? ""] ?? "주문 가능 여부 미확인");
  const recovery = intent && (
    <div className="notice notice-warning">
      <b>주문 결과 확인 필요</b>
      <p>{intent.stockCode} · {label(intent.side)} {intent.quantity}주. 이미 체결됐을 수 있습니다. 기존 주문을 먼저 조회하세요.</p>
      <button
        className="button"
        disabled={busy}
        onClick={() => void run(() => transact(true, true))}
      >
        기존 주문 조회
      </button>
      <button
        className="button"
        disabled={busy}
        onClick={() => void run(() => transact(true))}
      >
        기존 주문 재시도
      </button>
    </div>
  );
  const form = (
    <section className="panel order-panel" data-side={side}>
      {!sheet && <h2>모의 주문</h2>}
      <p className="order-security">{supportedName} <small>{code}</small></p>
      {!token && <p className="notice"><Link to="/login" state={{returnTo:"/stock/"+code}}>주문하려면 로그인하세요</Link> · <Link to="/signup" state={{returnTo:"/stock/"+code}}>회원가입</Link></p>}
      <div className="segment">
        {(["BUY", "SELL"] as const).map((s) => (
          <button key={s} aria-pressed={side === s} onClick={() => setSide(s)}>
            {label(s)}
          </button>
        ))}
      </div>
      <dl className="definition-list">
        <div>
          <dt>주문 가능 현금</dt>
          <dd>{money(account?.cash)}원</dd>
        </div>
        <div>
          <dt>보유 수량</dt>
          <dd>{held ?? "—"}주</dd>
        </div>
      </dl>
      <div className="quantity-field">
        <label htmlFor="paper-quantity">주문 수량</label>
        <div className="qty">
          <button
            aria-label="수량 감소"
            onClick={() => setAmount(String(Math.max(1, (qty ?? 1) - 1)))}
          >
            −
          </button>
          <input
            id="paper-quantity"
            inputMode="numeric"
            aria-invalid={!qty}
            value={amount}
            onChange={(e) => setAmount(e.target.value)}
          />
          <button
            aria-label="수량 증가"
            onClick={() =>
              setAmount(String(Math.min(2147483647, (qty ?? 0) + 1)))
            }
          >
            +
          </button>
        </div>
      </div>
      <p>
        예상 체결가 {money(q?.candidate.price)}원 · 잔량{" "}
        {q?.candidate.availableQuantity ?? "—"}주
      </p>
      <div className="order-total">
        <span>예상 주문 금액</span>
        <b>{money(estimatedGross(q?.candidate.price ?? null, qty))}원</b>
      </div>
      <button
        className={
          "button button-wide " +
          (side === "BUY" ? "button-buy" : "button-sell")
        }
        disabled={
          busy ||
          !account ||
          !!intent ||
          !qty ||
          q?.available !== true ||
          (q.candidate.availableQuantity ?? 0) < qty
        }
        onClick={() => {
          setMessage("");
          setSheet(false);
          setConfirm(true);
        }}
      >
        가상 {label(side)} 주문
      </button>
      <p className="fine-print">
        {q?.available !== true && decisionText}{!qty ? " 1주 이상의 정수를 입력하세요." : q?.available !== true ? null : qty > (q.candidate.availableQuantity ?? 0) ? "최우선 호가 잔량을 초과했습니다." : "최종 체결가는 주문 확정 시점의 반대편 호가로 정해집니다."}
      </p>
    </section>
  );
  const issue = missing && (
    <section className="notice">
      <strong>모의투자를 시작하세요</strong>
      <p>가상계좌를 발급하면 주문과 자산 관리를 시작할 수 있습니다.</p>
      <button className="button button-primary" disabled={busy} onClick={() => setIssueDialog(true)}>PAPER 가상계좌 발급</button>
    </section>
  );
  const header =
    view === "assets"
      ? "내 자산"
      : view === "history"
        ? "거래 내역"
        : supportedName;
  return (
    <main id="content" className="page">
      {view !== "detail" && (
        <div className="a-heading">
          <h1>{header}</h1>
        </div>
      )}
      {error && (
        <p role="alert" className="notice notice-error">
          {error}
        </p>
      )}
      {view !== "detail" && token && !account && !error && !missing && <p className="notice" role="status">내 가상계좌를 불러오는 중입니다.</p>}
      {issue}
      {issueDialog && <Dialog title="모의투자 계좌 발급" busy={busy} onClose={() => setIssueDialog(false)}>
        <p>AllInOneStock의 가상 자금으로 모의투자를 시작합니다. 기존 계좌가 있으면 그대로 사용합니다.</p>
        <div className="dialog-actions">
          <button className="button" disabled={busy} onClick={() => setIssueDialog(false)}>취소</button>
          <button className="button button-primary" disabled={busy} onClick={() => {
            setIssueDialog(false);
            void run(async () => {
              if (!token || getToken() !== token) throw Error("다시 로그인해 주세요.");
              try { await api.put("/paper/account"); }
              catch { throw Error("발급 응답을 확인하지 못했습니다. 기존 계좌를 다시 조회합니다."); }
              return "PAPER 계좌 발급 완료";
            });
          }}>동의하고 발급</button>
        </div>
      </Dialog>}
      {message && (
        <p className="notice" role="status">
          {message}
        </p>
      )}
      {!confirm && recovery}
      {view === "detail" && (
        <>
          <section className="panel a-stockhead paper-stockhead">
            <div>
              <div className="a-heading">
                <h1>{header}</h1>
                <button
                  aria-label="관심 종목"
                  disabled={watchDisabled}
                  aria-pressed={favorites.has(code)}
                  onClick={() => toggle(code)}
                >
                  {favorites.has(code) ? "★" : "☆"} 관심
                </button>
              </div>
              <div className="stock-price-line">
                <strong className="quote-price">
                  {money(position?.mark ?? publicMark.price)}
                  {(position?.mark ?? publicMark.price) != null && <small>원</small>}
                </strong>
                <span className="fine-print">평가 기준가</span>
              </div>
              <div className="quote-meta">
                <span>{code} · KRX · {sessionLabels[q?.candidate.session ?? ""] ?? "장 상태 미확인"}</span>
                <strong
                  role="status"
                  className={
                    q?.available === true ? "status-healthy" : "status-warning"
                  }
                >
                  {decisionText}
                </strong>
              </div>
              {markWarning && <p className="mark-warning">{markWarning}</p>}
              {synthetic && daily && <DailyQuoteFacts facts={daily} />}
            </div>
            {!marketStatus?.multiSymbol && <Ownership />}
          </section>
          <div className="a-detail-grid paper-detail-grid">
            <div>
              {marketStatus?.multiSymbol ? <CatalogMarketDetail key={code} status={marketStatus}/> : synthetic ? (
                <PriceChart
                  code={code}
                  mode="PAPER_FIXTURE"
                  onDailyFacts={setDaily}
                  listenerRef={listener}
                  isConnected={q?.available === true}
                  quoteFresh={q?.available === true}
                  now={q?.observedAt ?? 0}
                />
              ) : history &&
                q?.source === "KIS" &&
                q.candidate.generation &&
                q.candidate.environment ? (
                <PaperLiveChart
                  key={q.candidate.generation}
                  code={code}
                  generation={q.candidate.generation}
                  environment={q.candidate.environment}
                  now={q.observedAt}
                />
              ) : (
                <section className="panel">
                  <h2>가격 차트</h2>
                  <p>실제 시세 이력 미조회</p>
                  <button
                    className="button"
                    disabled={q?.available !== true}
                    onClick={() => setHistory(true)}
                  >
                    차트 이력 조회
                  </button>
                </section>
              )}
            </div>
            <section className="panel">
              <h2>주문 기준 호가</h2>
              {!quotes && <p className="fine-print">주문에 사용할 호가를 기다리고 있습니다.</p>}
              {quotes?.map((v, i) => (
                <div className="a-row" key={i}>
                  <span>{i === 0 ? "최우선 매도" : "최우선 매수"}</span>
                  <b>{money(v.candidate.price)}원</b>
                  <small>{v.candidate.availableQuantity ?? "—"}주</small>
                </div>
              ))}
            </section>
            <div className="desktop-order">{!sheet && form}</div>
          </div>
          {!marketStatus?.multiSymbol && <Ownership mobile />}
          {account && (
            <section className="panel detail-holdings">
              <h2>내 보유 현황</h2>
              <p>{held}주</p>
            </section>
          )}
          <div className="a-mobile-orders">
            {(["BUY", "SELL"] as const).map((v) => (
              <button
                key={v}
                className={v === "BUY" ? "button-buy" : "button-sell"}
                onClick={() => {
                  setSide(v);
                  setSheet(true);
                }}
              >
                {label(v)}
              </button>
            ))}
          </div>
        </>
      )}
      {view === "assets" && account && (
        <section className="panel" aria-label="계좌 요약">
          <div className="summary-grid paper-metrics">
            {Object.entries({
              "총 평가자산": account.totalAssets,
              "주문 가능 현금": account.cash,
              "보유 주식 평가액": account.totals.stockValue,
              "잔여 취득 원가": account.totals.cost,
              "누적 실현손익": account.totals.realized,
              미실현손익: account.totals.unrealized,
              "총 평가손익": account.totalPnl,
            }).map(([name, value]) => (
              <div className={name === "총 평가자산" ? "metric metric-feature" : "metric"} key={name}>
                <span>{name}</span>
                <strong className={name.includes("손익") ? tone(value) : undefined}>
                  {value === null ? "평가 불가" : (name.includes("손익") ? signed(value) : money(value)) + "원"}
                </strong>
              </div>
            ))}
          </div>
          <Allocation
            cash={account.cash}
            total={account.totalAssets}
            stock={account.totals.stockValue}
          />
          {account.totals.valuationStatus === "INCOMPLETE" && <p className="notice">평가 시세가 없는 보유 종목이 있어 총 평가자산을 산정할 수 없습니다.</p>}
          {account.totals.valuationStatus === "REFERENCE" && <p className="notice">총자산에 마지막 체결가 기준의 참고 평가액이 포함되어 있습니다.</p>}
          <h2 className="positions-heading">종목별 보유·거래 현황</h2>
          {account.positions.length === 0 && <p>보유 또는 거래한 종목이 없습니다.</p>}
          {account.positions.map(pos => <section className="position-card" key={pos.symbol}>
            <header><Link to={"/stock/"+pos.symbol}>{pos.name ?? pos.symbol} {pos.name && <small>{pos.symbol}</small>}</Link><span>{pos.shares ? "보유 중" : "보유 종료"}</span></header>
            <dl className="definition-list">
              <div><dt>보유 수량</dt><dd>{pos.shares}주</dd></div>
              <div><dt>취득 원가 / 평균 매입가</dt><dd>{money(pos.cost)}원 / {pos.average === null ? "—" : paperAverage(pos.average)+"원"}</dd></div>
              <div><dt>평가금액</dt><dd>{pos.stockValue === null ? "시세 미확인" : money(pos.stockValue)+"원"}</dd></div>
              {pos.shares > 0 && pos.markStatus !== "OBSERVED" && <div><dt>평가 상태</dt><dd className="status-warning">{markNotice(pos.markStatus)}</dd></div>}
              <div><dt>평가손익 / 수익률</dt><dd className={tone(pos.unrealized)}>{pos.unrealized === null ? "평가 불가" : signed(pos.unrealized)+"원"} / {pos.returnPercent == null ? "—" : pos.returnPercent+"%"}</dd></div>
              <div><dt>누적 실현손익</dt><dd className={tone(pos.realized)}>{signed(pos.realized)}원</dd></div>
            </dl>
            <Link to={"/orders?symbol="+pos.symbol}>이 종목 거래 내역</Link>
          </section>)}
        </section>
      )}
      {view === "history" && account && (
        <section className="panel" aria-label="체결 내역">
          <div className="history-fields">
            <label>종목 코드 <input inputMode="numeric" maxLength={6} placeholder="전체 종목" value={historySymbol} onChange={e=>{setHistorySymbol(e.target.value);resetSearch();}} /></label>
            <label>시작일 <input type="date" value={from} onChange={e=>{setFrom(e.target.value);resetSearch();}} /></label>
            <label>종료일 <input type="date" value={to} onChange={e=>{setTo(e.target.value);resetSearch();}} /></label>
          </div>
          <div className="a-filters">
            {["", "BUY", "SELL"].map((f) => (
              <button
                key={f}
                aria-pressed={filter === f}
                onClick={() => {
                  setFilter(f);
                  resetSearch();
                  setSelected(null);
                }}
              >
                {f === "BUY" ? "매수" : f === "SELL" ? "매도" : "전체"}
              </button>
            ))}
          </div>
          <p className="fine-print">
            최근 체결순 · KST
          </p>
          <div className="table-scroll">
            <table className="data-table trade-list paper-history">
              <thead>
                <tr>
                  {[
                    "종목",
                    "구분",
                    "수량",
                    "체결가",
                    "체결금액",
                    "거래 시각",
                    "상세",
                  ].map((h) => (
                    <th key={h}>{h}</th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {rows

                  .map((r) => (
                    <tr key={r.id}>
                      <td><Link to={"/stock/"+r.symbol}>{account.positions.find(pos => pos.symbol === r.symbol)?.name} <small>{r.symbol}</small></Link></td>
                      <td><span className={r.side === "BUY" ? "trade-side buy" : "trade-side sell"}>{label(r.side)}</span></td>
                      <td data-label="수량">{r.quantity}주</td>
                      <td data-label="체결가">{money(r.price)}원</td>
                      <td data-label="체결금액">{money(r.gross)}원</td>
                      <td>{when(r.executedAt)}</td>
                      <td>
                        <button
                          className="button"
                          onClick={() => setSelected(r)}
                        >
                          보기
                        </button>
                      </td>
                    </tr>
                  ))}
              </tbody>
            </table>
          </div>
          {historyStatus && <p className="history-state" role="status">{historyStatus}</p>}
          <div className="pagination">
            <button disabled={cursors.length===1} onClick={() => setCursors(c => c.slice(0,-1))}>
              이전
            </button>
            {cursors.length}
            <button
              disabled={!nextCursor}
              onClick={() => { if (nextCursor) setCursors(c => c[c.length-1] === nextCursor ? c : [...c,nextCursor]); }}
            >
              다음
            </button>
          </div>
        </section>
      )}
      {watchNotice && <p role="alert">{watchNotice} <button onClick={reload}>다시 조회</button></p>}
      {sheet && (
        <Dialog title="모의 주문 입력" onClose={() => setSheet(false)}>
          {form}
        </Dialog>
      )}
      {confirm && (
        <Dialog
          title={"가상 " + label(side) + " 주문 확인"}
          busy={busy}
          onClose={() => setConfirm(false)}
        >
          <p>{supportedName} · {code} · {qty}주</p>
          <p className="fine-print">확정 시점의 호가로 모의 체결되며 실제 거래 가격과 다를 수 있습니다.</p>
          <div className="order-total">
            예상 주문 금액{" "}
            <b>{money(estimatedGross(q?.candidate.price ?? null, qty))}원</b>
          </div>
          {message && <p role="status">{message}</p>}
          {recovery}
          <div className="dialog-actions">
            {!intent && <button className="button" disabled={busy} onClick={() => setConfirm(false)}>취소</button>}
            <button
              className={`button ${side === "BUY" ? "button-buy" : "button-sell"}`}
              disabled={
                busy ||
                !!intent ||
                !qty ||
                q?.available !== true ||
                (q.candidate.availableQuantity ?? 0) < qty
              }
              onClick={() => void run(() => transact(false))}
            >
              {label(side)} 주문 확정
            </button>
          </div>
        </Dialog>
      )}
      {selected && (
        <Dialog title="거래 상세" onClose={() => setSelected(null)}>
          <p>
            {selected.symbol} · {when(selected.executedAt)} · {label(selected.side)}{" "}
            {selected.quantity}주
          </p>
          <p>
            확정 체결가 {money(selected.price)}원 · 확정 금액{" "}
            {money(selected.gross)}원
          </p>
          <p>체결 정책 · {policyName(selected.policy)}</p>
        </Dialog>
      )}
    </main>
  );
}
