import { useEffect, useState } from "react";
import api from "../api/axios";
import { getToken } from "../api/auth";
import { clearIntent, lookup, pending, type Intent } from "../api/orders";

// Only look for this account's old DEMO intent. Never send an order from this view.
export default function LegacyRecovery() {
  const [item, setItem] = useState<{scope: string; intent: Intent} | null>(null);
  const [message, setMessage] = useState("");
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    const request = new AbortController();
    let ownScope = "";
    const sync = () => {
      if (!ownScope) return;
      try {
        const intent = pending(ownScope);
        setItem(intent ? {scope: ownScope, intent} : null);
      } catch { setMessage("이전 DEMO 주문을 확인할 수 없습니다. 주문한 계정으로 로그인해 주세요."); }
    };
    // A fresh PAPER account normally has no legacy intent on this origin.
    const hasLegacy = () => Object.keys(localStorage).some(key => /^aio:pending:v1:[0-9a-f]{64}$/.test(key));
    let loading = false;
    const update = async () => {
      if (ownScope) { sync(); return; }
      if (loading || !hasLegacy()) return;
      loading = true;
      try {
        const { data } = await api.get("/orders/recovery-scope", {signal: request.signal});
        if (!request.signal.aborted && /^[0-9a-f]{64}$/.test(data.scope)) {
          ownScope = data.scope;
          sync();
        }
      } catch { /* Other accounts' intents stay private and untouched. */ }
      finally { loading = false; }
    };
    void update();
    window.addEventListener("storage", update);
    window.addEventListener("order-intent", update);
    return () => {
      request.abort();
      window.removeEventListener("storage", update);
      window.removeEventListener("order-intent", update);
    };
  }, []);
  if (!item && !message) return null;
  const check = async () => {
    if (!item || busy) return;
    const token = getToken();
    setBusy(true);
    try {
      await navigator.locks.request("aio:pending:v1:" + item.scope, async () => {
        if (getToken() !== token || pending(item.scope)?.key !== item.intent.key) return;
        const result = await lookup(item.intent);
        if (getToken() !== token || pending(item.scope)?.key !== item.intent.key) return;
        if (result.outcome === "CONFIRMED") {
          clearIntent(item.scope);
          setMessage("이전 DEMO 주문의 체결을 확인했습니다.");
        } else setMessage("아직 체결 기록이 없습니다. 이전 DEMO 주문을 다시 조회하세요.");
      });
    } catch { setMessage("이전 DEMO 원장을 조회할 수 없습니다. 확인 정보는 보존됩니다."); }
    finally { setBusy(false); }
  };
  return <section className="notice notice-warning" aria-label="이전 DEMO 주문 조회">
    {item && <><strong>이전 DEMO 미확정 주문</strong><p>원래 계좌의 체결 기록을 확인하세요.</p>
      <button className="button" disabled={busy} onClick={() => void check()}>이전 주문 결과 조회</button></>}
    {message && <p role="status">{message}</p>}
  </section>;
}
