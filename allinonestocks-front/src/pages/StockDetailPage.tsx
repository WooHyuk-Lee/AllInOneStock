import DailyQuoteFacts, {
  type DailyFacts,
} from "../components/DailyQuoteFacts";
import Dialog from "../components/Dialog";
import { useFavorites } from "../hooks/useFavorites";
import Ownership from "../components/Ownership";
import { useEffect, useRef, useState, useCallback } from "react";
import { Link, useParams } from "react-router-dom";
import PriceChart from "../components/PriceChart";
import type { ChartQuote, ChartMode } from "../utils/chart";
import { useStockSocket } from "../hooks/useStockSocket";
import { usePendingOrder } from "../hooks/usePendingOrder";
import { usePortfolio } from "../hooks/usePortfolio";
import type { OrderRow } from "../types/trading";
import OrderBook from "../components/OrderBook";
import OrderModal from "../components/OrderModal";
import api from "../api/axios";
import { money, tone } from "../utils/format";
export default function StockDetailPage() {
  const { stockCode } = useParams();
  // Keyed child resets quote/chart/order state when navigating to another symbol.
  return <StockDetail key={stockCode} code={stockCode || "005930"} />;
}
function StockDetail({ code }: { code: string }) {
  const [daily, setDaily] = useState<DailyFacts | null>(null);
  const [chartMode, setChartMode] = useState<ChartMode | null>(null);
  const chartListener = useRef<(q: ChartQuote) => void>(() => {});
  const onTrade = useCallback((q: ChartQuote) => chartListener.current(q), []);
  const [sheet, setSheet] = useState(false);
  const { favorites, toggle } = useFavorites("DEMO");
  const { stockData, isConnected, orderBook } = useStockSocket(
    code,
    onTrade,
    chartMode === "DEMO",
  );
  const portfolio = usePortfolio();
  const hasPending = usePendingOrder(portfolio.data?.scope);
  const [info, setInfo] = useState<{ name: string; market: string } | null>(
      null,
    ),
    [infoError, setInfoError] = useState("");
  const [side, setSide] = useState<"BUY" | "SELL">("BUY"),
    [quantity, setQuantity] = useState("1"),
    [confirming, setConfirming] = useState(false);
  const [filled, setFilled] = useState<OrderRow | null>(null),
    [now, setNow] = useState(Date.now);
  const [service, setService] = useState<{
    mode: string;
    connection: string;
    liveOrdersEnabled: boolean;
  } | null>(null);
  useEffect(() => {
    let active = true;
    api
      .get(`/stocks/${code}`)
      .then((r) => {
        if (active) setInfo(r.data);
      })
      .catch(() => {
        if (active)
          setInfoError(
            "종목 정보를 불러오지 못했습니다. 목록에서 종목을 다시 선택해 주세요.",
          );
      });
    const timer = setInterval(() => setNow(Date.now()), 1000);
    const refresh = () =>
      api
        .get("/stocks/market-status")
        .then((r) => {
          if (active) {
            setService(r.data);
            setChartMode(r.data.mode === "DEMO" ? "DEMO" : null);
          }
        })
        .catch(() => {
          if (active) {
            setService(null);
            setChartMode(null);
          }
        });
    void refresh();
    const statusTimer = setInterval(refresh, 3000);
    return () => {
      active = false;
      clearInterval(timer);
      clearInterval(statusTimer);
    };
  }, [code]);
  const age = stockData ? now - stockData.receivedAt : Infinity;
  const invalid =
    !!stockData &&
    (!stockData.valid ||
      stockData.code !== code ||
      !Number.isSafeInteger(stockData.price) ||
      stockData.price <= 0 ||
      !Number.isFinite(stockData.receivedAt) ||
      !Number.isFinite(stockData.sourceTime) ||
      stockData.sourceTime > now + 2000 ||
      stockData.receivedAt > now + 2000 ||
      stockData.source !== service?.mode);
  const delayed =
    !!stockData && (age > 20000 || now - stockData.sourceTime > 20000);
  const quoteLabel = !isConnected
    ? "연결 끊김"
    : invalid
      ? "유효하지 않은 시세"
      : !stockData
        ? "시세 대기 중"
        : delayed
          ? "시세 지연"
          : null;
  const priceSafe = isConnected && !!stockData && !invalid && !delayed;
  const modeReady =
    !!service &&
    service.mode === "DEMO" &&
    service.connection === "DEMO_RUNNING";
  const qty = Number(quantity),
    validQty =
      /^\d+$/.test(quantity) &&
      Number.isSafeInteger(qty) &&
      qty >= 1 &&
      qty <= 2147483647;
  const estimate =
    priceSafe && validQty ? BigInt(stockData!.price) * BigInt(qty) : null;
  const balance = portfolio.data?.cash ?? null;
  const holdings =
    portfolio.data?.holdings.find((h) => h.stockCode === code)?.quantity ?? 0;
  const insufficient =
    estimate != null &&
    side === "BUY" &&
    balance != null &&
    estimate > BigInt(balance);
  const excess =
    side === "SELL" && validQty && !!portfolio.data && qty > holdings;
  const canOrder =
    priceSafe &&
    modeReady &&
    validQty &&
    !!portfolio.data &&
    !insufficient &&
    !excess &&
    !infoError &&
    !hasPending;
  const orderPanel = (
    <section className="panel order-panel" aria-label="모의 주문">
      <h2>모의 주문</h2>
      <div className="segment" aria-label="매수 매도 선택">
        <button aria-pressed={side === "BUY"} onClick={() => setSide("BUY")}>
          매수
        </button>
        <button aria-pressed={side === "SELL"} onClick={() => setSide("SELL")}>
          매도
        </button>
      </div>
      <dl className="definition-list">
        <div>
          <dt>가용 현금</dt>
          <dd>
            {money(balance)}
            {balance != null && "원"}
          </dd>
        </div>
        <div>
          <dt>보유 수량</dt>
          <dd>{portfolio.data ? `${money(holdings)}주` : "—"}</dd>
        </div>
        <div>
          <dt>현재 참고 가격</dt>
          <dd>{priceSafe ? `${money(stockData!.price)}원` : "확인 필요"}</dd>
        </div>
      </dl>
      <label className="field" htmlFor="quantity">
        주문 수량
        <span className="qty">
          <button
            type="button"
            aria-label="수량 감소"
            onClick={() =>
              setQuantity(String(Math.max(1, (validQty ? qty : 1) - 1)))
            }
          >
            −
          </button>
          <input
            id="quantity"
            type="number"
            min="1"
            max="2147483647"
            step="1"
            inputMode="numeric"
            value={quantity}
            onChange={(e) => setQuantity(e.target.value)}
            aria-invalid={!validQty}
            aria-describedby="quantity-help"
            className="text-right"
          />
          <button
            type="button"
            aria-label="수량 증가"
            onClick={() =>
              setQuantity(
                String(Math.min(2147483647, (validQty ? qty : 0) + 1)),
              )
            }
          >
            +
          </button>
        </span>
      </label>
      <p id="quantity-help" className="text-xs text-slate-500">
        1주 이상 정수로 입력해 주세요.
      </p>
      <div className="order-total">
        <span>예상 주문 금액</span>
        <strong>
          {money(estimate)}
          {estimate != null && "원"}
        </strong>
      </div>
      {!portfolio.loggedIn ? (
        <Link className="button button-primary" to="/login">
          로그인 후 주문하기
        </Link>
      ) : (
        <button
          className={`button ${side === "BUY" ? "button-buy" : "button-sell"} button-wide`}
          disabled={!canOrder}
          onClick={() => {
            setFilled(null);
            setSheet(false);
            setConfirming(true);
          }}
        >
          {side === "BUY" ? "매수" : "매도"} 주문 확인
        </button>
      )}
      {(insufficient || excess || !validQty) && (
        <p className="text-xs positive" role="status">
          {insufficient
            ? "가용 현금이 부족합니다."
            : excess
              ? "보유 수량을 초과했습니다."
              : "수량은 1 이상의 정수여야 합니다."}
        </p>
      )}
      {hasPending && (
        <p className="text-xs text-amber-800" role="status">
          미확정 주문이 있습니다. 상단 복구 안내에서 결과를 먼저 확인해 주세요.
        </p>
      )}
      {portfolio.error && (
        <p className="text-xs positive" role="alert">
          {portfolio.error}
        </p>
      )}
      {!modeReady && (
        <p className="text-xs text-amber-800">
          {service?.mode === "LIVE" && !service.liveOrdersEnabled
            ? "LIVE 신규 주문은 현재 중지되어 있습니다."
            : "주문 가능 여부를 확인하고 있습니다."}
        </p>
      )}
      <p className="text-xs text-slate-500 leading-relaxed">
        체결 시점에 따라 최종 금액이 달라질 수 있습니다.
      </p>
    </section>
  );
  return (
    <main id="content" className="page a-detail">
      <section className="panel a-stockhead">
        <div>
          <div className="a-heading">
            <h1>{info?.name || code}</h1>
            <button
              aria-label="관심 종목"
              aria-pressed={favorites.has(code)}
              onClick={() => toggle(code)}
            >
              {favorites.has(code) ? "★" : "☆"}
            </button>
          </div>
          <div className="stock-price-line">
            <div className="quote-price">
              {stockData ? money(stockData.price) : "—"}
              <small>원</small>
            </div>
            <p className={`quote-change ${tone(stockData?.rate ?? null)}`}>
              {stockData ? (
                <>
                  {stockData.rate > 0
                    ? "▲ 상승"
                    : stockData.rate < 0
                      ? "▼ 하락"
                      : "— 보합"}{" "}
                  · {stockData.change > 0 ? "+" : ""}
                  {money(stockData.change)}원 ({stockData.rate > 0 ? "+" : ""}
                  {stockData.rate}%)
                </>
              ) : (
                "새로운 시세를 기다리고 있습니다."
              )}
            </p>
          </div>
          <div className="quote-meta">
            <span>
              {code} · {info?.market || "시장 확인 중"}
            </span>
            {quoteLabel && <strong className="status-warning" role="status">{quoteLabel} · 주문 불가</strong>}
          </div>
          {daily && chartMode && <DailyQuoteFacts facts={daily} />}
        </div>
        <Ownership />
      </section>
      {infoError && (
        <p className="notice notice-error" role="alert">
          {infoError}
        </p>
      )}
      {filled && (
        <div className="notice notice-success" role="status">
          <b>
            {filled.type === "BUY" ? "매수" : "매도"} 체결 완료 · 주문 #
            {filled.id}
          </b>
          <p>
            {filled.quantity}주 · 최종 체결가 {money(filled.price)}원 · 확정
            거래금액 {money(filled.totalAmount)}원
          </p>
          <Link to="/orders" className="underline">
            주문 내역 확인 →
          </Link>
        </div>
      )}

      <div className="a-detail-grid">
        <div>
          {chartMode ? (
            <PriceChart
              now={now}
              key={code + chartMode}
              code={code}
              mode={chartMode}
              onDailyFacts={setDaily}
              listenerRef={chartListener}
              isConnected={isConnected}
              quoteFresh={priceSafe}
            />
          ) : (
            <section className="panel">차트 연결 확인 중</section>
          )}
        </div>
        <OrderBook
          currentPrice={stockData?.price ?? null}
          data={orderBook}
          stale={
            !isConnected || !orderBook || now - orderBook.sourceTime > 20000
          }
        />
        <div className="desktop-order">{!sheet && orderPanel}</div>
      </div>
      <Ownership mobile />
      <section className="panel detail-holdings">
        <h2>내 보유 현황</h2>
        <p>{portfolio.data ? holdings + "주" : "로그인 후 확인"}</p>
      </section>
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
            {v === "BUY" ? "매수" : "매도"}
          </button>
        ))}
      </div>
      {sheet && (
        <Dialog title="모의 주문 입력" onClose={() => setSheet(false)}>
          {orderPanel}
        </Dialog>
      )}
      {confirming && (
        <OrderModal
          onClose={() => setConfirming(false)}
          stockCode={code}
          stockName={info?.name || code}
          currentPrice={stockData?.price || 0}
          quantity={qty}
          type={side}
          canOrder={canOrder}
          onFilled={(row) => {
            setFilled(row);
            portfolio.reload();
          }}
        />
      )}
    </main>
  );
}
