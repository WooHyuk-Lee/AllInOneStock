import { useEffect, useRef, useState } from "react";
import api from "../api/axios";
import { isAxiosError } from "axios";
import Ownership, {type Holding} from "./Ownership";
import PriceChart from "./PriceChart";
import type { Candle, ChartQuote } from "../utils/chart";

type Level = { price: string | number; quantity: string | number };
type Quote = { holding?:Holding; minute?:Candle; price?: number; change?: number; rate?: number; receivedAt?: number;
  askLevels?: Level[]; bidLevels?: Level[]; sourceTime?: number | null; state?: string };
type Display = { code: string; environment: string; venue: string; market: string; source: string;
  generation: string; trade: Quote; book: Quote };
export type MarketStatus = { code: string; state: string; source:string; market: string; environment: string; stream: boolean; financialAuthority?: boolean; multiSymbol: boolean };
const messages: Record<string,string> = {
  PROVIDER_OFF:"시세 미연결", UNSUPPORTED:"이 상품은 KRX 시세 조회 미지원", NOT_IN_SESSION:"시세 조회 대상 아님",
  SESSION_UNAVAILABLE:"시세 미연결", NO_STREAM:"실시간 시세 미연결", WAITING:"시세 대기 중", SENT:"시세 대기 중", ACK:"시세 대기 중",
  STALE:"시세 지연", DISCONNECTED:"연결 끊김", ACK_UNCONFIRMED:"연결 확인 중",
  RELEASE_UNCONFIRMED:"연결 확인 중", SUBSCRIPTION_LIMIT:"실시간 시세 이용 제한", QUEUE_FULL:"잠시 후 다시 조회하세요",
  REST_BUDGET:"시세 조회 한도 도달", RATE_LIMITED:"시세 조회 제한", BACKOFF:"잠시 후 다시 조회하세요", READ_TIMEOUT:"조회 시간 초과",
};
function label(state?: string) {
  return state ? messages[state] ?? (/[가-힣]/.test(state) ? state : "시세 상태 미확인") : "조회 중";
}
function delayed(quote: Quote | null | undefined, now: number) {
  return typeof quote?.receivedAt === "number" &&
    (now - quote.receivedAt > 20000 || (typeof quote.sourceTime === "number" && now - quote.sourceTime > 20000));
}
function quoteNotice(quote: Quote | null, state: string | undefined, now: number) {
  if (state === "DISCONNECTED") return "연결 끊김";
  if (state === "STALE" || delayed(quote, now)) return "시세 지연";
  if (state !== "LIVE") return label(state);
  if (!quote?.receivedAt || !quote.sourceTime || quote.sourceTime > now + 2000 || quote.receivedAt > now + 2000)
    return "시세 확인 중";
  return null;
}
const signedChange = new Intl.NumberFormat("ko-KR", { signDisplay: "exceptZero", maximumFractionDigits: 4 });
function number(value?: number|string) { return value != null && value !== "" && Number.isFinite(Number(value)) ? Number(value).toLocaleString("ko-KR") : "—"; }

export default function CatalogMarketDetail({ status }: { status: MarketStatus }) {
  const { code, environment, market } = status;
  const path="/catalog/symbols/"+encodeURIComponent(code)+"/market";
  const active=status.state==="READY";
  const [snapshot,setSnapshot]=useState<Quote|null>(null);
  const [frame,setFrame]=useState<Display|null>(null);
  const [error,setError]=useState("");
  const [connection,setConnection]=useState("WAITING");
  const [now,setNow]=useState(Date.now);
  const bootstrapValid=useRef(true);
  const priorGeneration=useRef("");
  const liveBar=useRef<(bar:Candle)=>void>(()=>{});
  const listener=useRef<(q: ChartQuote)=>void>(()=>{});
  useEffect(()=>{
    if(!active) return;
    const controller=new AbortController();
    api.get(path+"/snapshot",{signal:controller.signal,timeout:30000}).then(({data})=>{
      if(!controller.signal.aborted && bootstrapValid.current && data.code===code && data.environment===environment && data.market===market && data.venue==="KRX" && data.source===(status.source==="SYNTHETIC"?"SYNTHETIC":"KIS_"+environment))
        setSnapshot(data);
    }).catch(e=>{if(!controller.signal.aborted)setError(isAxiosError(e)?e.response?.data?.status ?? "조회 실패":"조회 실패");});
    const timer=window.setInterval(()=>setNow(Date.now()),1000);
    return ()=>{controller.abort();window.clearInterval(timer);};
  },[active,code,environment,market,path,status.source]);
  useEffect(()=>{
    if(!active || !status.stream) return;
    let ended=false, timer=0;
    const ws=new WebSocket((location.protocol==="https:"?"wss://":"ws://")+location.host+"/ws-market-detail/"+code);
    ws.onopen=()=>{if(!ended)ws.send("next");};
    ws.onmessage=event=>{
      if(ended)return;
      try{
        const value:Display=JSON.parse(event.data);
        if(value.code===code && value.venue==="KRX" && value.source===status.source && value.environment===environment && value.market===market){
          if(priorGeneration.current && priorGeneration.current!==value.generation){
            bootstrapValid.current=false;setSnapshot(null);
          }
          priorGeneration.current=value.generation;
          if(value.trade.state==="LIVE" && value.trade.minute)liveBar.current(value.trade.minute);
          setFrame(value);setConnection(value.trade.state ?? "WAITING");
        }
      }catch{setConnection("응답 형식 오류");}
      timer=window.setTimeout(()=>{if(!ended&&ws.readyState===WebSocket.OPEN)ws.send("next");},300);
    };
    ws.onclose=e=>{if(!ended){bootstrapValid.current=false;setSnapshot(null);setFrame(null);setConnection(e.reason||"DISCONNECTED");}};
    return ()=>{ended=true;window.clearTimeout(timer);ws.close();};
  },[active,code,environment,market,status.stream,status.source]);
  if(!active)return <><p className="notice" role="status">{label(status.state)} · 가격과 차트를 볼 수 없습니다.</p><Ownership/><Ownership mobile/></>;
  const trade=frame?.trade.price!==undefined?frame.trade:snapshot;
  const book=frame?.book.askLevels?frame.book:snapshot;
  const holding=snapshot?.holding?.code===code ? snapshot.holding : undefined;
  const tradeNotice = quoteNotice(trade, status.stream ? connection : "NO_STREAM", now);
  const bookNotice = quoteNotice(book, status.stream ? frame?.book.state ?? connection : "NO_STREAM", now);
  return <>
    <section className="panel current-quote">
      <h2>현재가</h2>
      <div className="stock-price-line">
        <strong className="quote-price">{number(trade?.price)}{trade?.price != null ? <small>원</small> : null}</strong>
        {(tradeNotice || (error && !trade)) && <span role="status" className="status-warning">
          {error && !trade ? label(error) : tradeNotice}
          {trade?.price != null && " · 마지막 시세 기준"}
        </span>}
      </div>
      <p>전일 대비 <b className={Number(trade?.change) > 0 ? "positive" : Number(trade?.change) < 0 ? "negative" : ""}>{trade?.change != null ? signedChange.format(trade.change)+"원" : "미제공"} · 등락률 {trade?.rate != null ? signedChange.format(trade.rate)+"%" : "미제공"}</b> · 전일 종가 {trade?.price != null && trade.change != null ? number(trade.price-trade.change)+"원" : "미제공"}</p>
    </section>
    <PriceChart code={code} kis syntheticDisplay={status.source==="SYNTHETIC"} historyPath={path+"/chart"} mode="LIVE" listenerRef={listener} liveBarRef={liveBar}
      isConnected={connection==="LIVE"} quoteFresh={connection==="LIVE" && now-(frame?.trade.sourceTime??0)<=20000} now={now}/>
    <details className="panel depth-panel"><summary>전체 호가와 잔량</summary>
      {bookNotice && book?.askLevels && <p role="status">{bookNotice} · 마지막 호가 기준</p>}
      {book?.askLevels && book.bidLevels ? <div className="table-wrap"><table><thead><tr><th>매도 잔량</th><th>매도 호가</th><th>매수 호가</th><th>매수 잔량</th></tr></thead>
        <tbody>{book.askLevels.map((ask,i)=><tr key={i}><td>{number(ask.quantity)}</td><td>{number(ask.price)}</td><td>{number(book.bidLevels?.[i]?.price)}</td><td>{number(book.bidLevels?.[i]?.quantity)}</td></tr>)}</tbody></table></div>:<p>{bookNotice ?? "호가 대기 중"}</p>}
    </details>
    <Ownership holding={holding}/><Ownership mobile holding={holding}/>
  </>;
}
