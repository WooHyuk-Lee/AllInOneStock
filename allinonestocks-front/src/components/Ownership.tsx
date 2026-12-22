import { useId, useState } from "react";

export type Holding = {code:string;percent:number|null;status:string;observedAt:number;basisDate:string|null};
function Composition({holding}:{holding?:Holding}) {
  const ratio=holding?.percent;
  const valid=holding?.status==="SAME_SNAPSHOT" && typeof ratio==="number" && Number.isFinite(ratio) && ratio>=0 && ratio<=100;
  return <>
    <span className="ownership-ring" aria-hidden="true" style={valid ? {border:0,background:`radial-gradient(circle,white 58%,transparent 60%),conic-gradient(var(--navy) ${ratio}%,#e5ebf3 0)`} : undefined}>
      {valid ? ratio.toFixed(2)+"%" : "—"}
    </span>
    <div><h3>주주 구성</h3><p>외국인 보유율 {valid ? ratio.toFixed(2)+"%" : "미확인"}</p>
      <small>{valid ? "그 외 "+(100-ratio).toFixed(2)+"% · 기준일 "+(holding?.basisDate ?? "미제공") : "보유 수량 미제공"}</small>
    </div>
  </>;
}

export default function Ownership({ mobile = false, holding }: { mobile?: boolean; holding?:Holding }) {
  const [open, setOpen] = useState(false);
  const id = useId();
  if (!mobile)
    return (
      <aside
        className="ownership ownership-desktop"
        aria-label="주주 구성"
      >
        <Composition holding={holding} />
      </aside>
    );
  return (
    <aside className="ownership-mobile panel">
      <button
        type="button"
        aria-expanded={open}
        aria-controls={id}
        onClick={() => setOpen(!open)}
      >
        <strong>주주 구성</strong>
        <span>외국인 보유율 {holding?.percent!=null ? holding.percent.toFixed(2)+"%" : "미확인"}</span>
        <b aria-hidden="true">{open ? "−" : "+"}</b>
      </button>
      <div id={id} hidden={!open}>
        <div className="ownership">
          <Composition holding={holding} />
        </div>
      </div>
    </aside>
  );
}
