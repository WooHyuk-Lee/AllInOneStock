import { useEffect, useRef, useState, useSyncExternalStore } from "react";
import api from "../api/axios";
import { getToken } from "../api/auth";
import { useSession } from "./useSession";

type Mode = "DEMO" | "PAPER";
type Entry = { code: string; name: string; market: string; active: boolean };
const empty: ReadonlySet<string> = new Set();
let demo = empty;
const listeners = new Set<() => void>();
function subscribe(fn: () => void) {
  listeners.add(fn);
  return () => { listeners.delete(fn); };
}
window.addEventListener("auth-change", () => { demo = empty; listeners.forEach(fn => fn()); });

export function useFavorites(mode: Mode) {
  const token = useSession();
  const temporary = useSyncExternalStore(subscribe, () => demo);
  const [snapshot, setSnapshot] = useState<{ owner: string; entries: Entry[] } | null>(null);
  const [notice, setNotice] = useState("");
  const [busy, setBusy] = useState(false);
  const revision = useRef(0);
  const writing = useRef(false);
  const [refresh, setRefresh] = useState(0);
  useEffect(() => {
    const request = new AbortController();
    const current = ++revision.current;
    writing.current = false;
    setBusy(false); setNotice(""); setSnapshot(null);
    if (mode === "PAPER" && token) {
      api.get<Entry[]>("/paper/watchlist", { signal: request.signal }).then(({data}) => {
        if (current === revision.current && token === getToken()) setSnapshot({owner: token, entries: data});
      }).catch(() => { if (!request.signal.aborted) setNotice("관심 종목을 불러오지 못했습니다."); });
    }
    return () => { revision.current = current+1; request.abort(); };
  }, [token, mode, refresh]);
  const entries = snapshot?.owner === token ? snapshot?.entries ?? [] : [];
  const favorites = mode === "DEMO" ? temporary : new Set(entries.map(e => e.code));
  async function toggle(code: string) {
    if (mode === "DEMO") {
      const next = new Set(demo);
      if (next.has(code)) next.delete(code); else next.add(code);
      demo = next; listeners.forEach(fn => fn()); return;
    }
    if (!token || !snapshot || snapshot.owner !== token || writing.current) return;
    writing.current = true; setBusy(true); setNotice("");
    const current = revision.current;
    try {
      const path = "/paper/watchlist/" + encodeURIComponent(code);
      if (favorites.has(code)) await api.delete(path); else await api.put(path);
      const {data} = await api.get<Entry[]>("/paper/watchlist");
      if (current === revision.current && getToken() === token) setSnapshot({owner: token, entries: data});
    } catch {
      if (current === revision.current) setNotice("저장 상태를 확인하지 못했습니다. 다시 조회해 주세요.");
    } finally {
      if (current === revision.current) { writing.current = false; setBusy(false); }
    }
  }
  return {favorites, entries, toggle, notice, loading: mode === "PAPER" && Boolean(token) && snapshot?.owner !== token && !notice, reload: () => setRefresh(n => n+1),
    disabled: mode === "PAPER" && (!token || snapshot?.owner !== token || busy || Boolean(notice))};
}
