import { useEffect, useState } from "react";
import api from "../api/axios";

type IndexRow = {code: string; name: string; status: string; points: number | null; change: number | null; rate: number | null};
type Result = {group: string; source: string; basisDate: string | null; observedAt?: number; session: string; status: string; reason?: string; rows: IndexRow[]};
const states: Record<string,string> = {PROVIDER_OFF:"시세 미연결", SESSION_UNAVAILABLE:"연결 끊김", UNAVAILABLE:"조회 실패", STALE:"시세 지연 · 이전 값 표시"};
const sessions: Record<string,string> = {HOLIDAY:"휴장", CLOSED:"장 종료", UNKNOWN_DAY:"장 상태 미확인", CONTINUOUS:"접속매매", OPENING_AUCTION:"시가 단일가", CLOSING_AUCTION:"종가 단일가", PRE_OPEN:"개장 전"};
const point = new Intl.NumberFormat("ko-KR",{maximumFractionDigits:6});
const signed = new Intl.NumberFormat("ko-KR",{maximumFractionDigits:6,signDisplay:"exceptZero"});

function IndexGroup({group,name}:{group:string;name:string}) {
  const [value,setValue]=useState<Result|null>(null);
  const [failed,setFailed]=useState(false);
  useEffect(()=>{
    const controller=new AbortController();
    const read=()=>api.get<Result>("/catalog/market-information/"+group,{signal:controller.signal,timeout:30000})
      .then(({data})=>{if (!controller.signal.aborted && data.group===group) {setValue(data);setFailed(false);}})
      .catch(()=>{if (!controller.signal.aborted) {
        setFailed(true);
        setValue(previous => previous?.observedAt && Date.now()-previous.observedAt<=900000 ? previous : null);
      }});
    void read();
    const timer=window.setInterval(()=>{if(document.visibilityState==="visible")void read();},120000);
    return ()=>{controller.abort();window.clearInterval(timer);};
  },[group]);
  const stamp=value?.observedAt;
  return <section className="index-summary" aria-label={name}>
    <strong>{name}</strong>
    <p className="quote-meta" role="status">{[
        failed ? (stamp ? "갱신 실패 · 이전 값 표시" : "조회 실패") :
          !value ? "조회 중" : value.status === "OBSERVED" ? null : states[value.status] ?? "미확인",
        !failed && (value?.reason === "REST_BUDGET" || value?.reason === "INFORMATION_BUDGET") && "지수 조회 한도 도달",
        value && value.status !== "PROVIDER_OFF" && (sessions[value.session] ?? "장 상태 미확인"),
      ].filter(Boolean).join(" · ")}</p>
    {value?.rows.map(row=><div key={row.code} className="index-observation">
      {group==="sectors" && <span>{row.name}</span>}
      {row.points!==null && row.change!==null && row.rate!==null ?
        <><b>{point.format(row.points)} pt</b><span className={row.change > 0 ? "positive" : row.change < 0 ? "negative" : "neutral"}>전일 대비 {signed.format(row.change)} pt · {signed.format(row.rate)}%</span></> :
        <span>수치 미제공</span>}
    </div>)}
    {value?.basisDate && <small>기준일 {value.basisDate}</small>}
  </section>;
}

export default function MarketOverview({sector}:{sector:boolean}) {
  return <div className="market-indices">{sector ? <IndexGroup key="sector" group="sectors" name="코스피 주요 업종"/>
    : <><IndexGroup key="kospi" group="0001" name="코스피"/><IndexGroup key="kosdaq" group="1001" name="코스닥"/></>}</div>;
}
