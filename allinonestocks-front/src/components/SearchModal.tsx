import { useEffect, useRef, useState } from "react";
import { useNavigate } from "react-router-dom";
import api from "../api/axios";
import Icon from "./Icon";
export type SymbolItem = { code: string; name: string; market?: string; product?: string };
function same(left: string, right: string) {
  const key = (s: string) => s.normalize("NFKC").replace(/\s+/gu, "").toLowerCase();
  return key(left) === key(right);
}
export default function SearchModal({
  stocks,
  paper,
}: {
  stocks: SymbolItem[];
  paper: boolean;
}) {
  const go = useNavigate(),
    input = useRef<HTMLInputElement>(null),
    [text, setText] = useState(""),
    [open, setOpen] = useState(false),
    [composing, compose] = useState(false),
    [index, select] = useState(-1);
  const pendingEnter = useRef<string | null>(null);
  const [market, setMarket] = useState("");
  const [answer, setAnswer] = useState<{
    query: string;
    market: string;
    rows: SymbolItem[];
    failed: boolean;
  } | null>(null);
  const query = text.trim(),
    normalized = query.toUpperCase();
  const local = stocks.filter(
    (s) => s.code.includes(normalized) || s.name.includes(query),
  );
  const needsSearch = !!query && (paper || !/^[A-Za-z0-9]+$/.test(query));
  const loaded = answer?.query === query && answer.market === market,
    loading = needsSearch && !loaded;
  const rows = needsSearch ? (loaded ? answer.rows : []) : local.filter(s => !market || s.market === market);
  useEffect(() => {
    if (!needsSearch || composing) return;
    const request = new AbortController();
    const timer = setTimeout(async () => {
      try {
        const { data } = await api.get<SymbolItem[]>(paper ? "/catalog/search" : "/stocks/search", {
          params: paper ? { q: query, market: market || undefined } : { keyword: query },
          signal: request.signal,
        });
        if (request.signal.aborted) return;
        const matches = paper ? data : data.filter(s => stocks.some(item => item.code === s.code));
        if (pendingEnter.current === query) {
          pendingEnter.current = null;
          const exact = matches.find(s => same(s.name, query) || same(s.code, query));
          if (exact) { setOpen(false); go("/stock/" + encodeURIComponent(exact.code)); }
        }
        setAnswer({
            query, market,
            failed: false,
            rows: matches,
          });
      } catch {
        if (!request.signal.aborted)
          setAnswer({ query, market, failed: true, rows: [] });
      }
    }, 220);
    return () => {
      clearTimeout(timer);
      request.abort();
    };
  }, [query, market, paper, go, needsSearch, stocks, composing]);
  function choose(s: SymbolItem) {
    pendingEnter.current = null;
    setOpen(false);
    go("/stock/" + encodeURIComponent(s.code));
  }
  function submit() {
    if (composing || !query) return;
    if (loading) { pendingEnter.current = query; return; }
    const exact = rows.find((s) => same(s.code,query) || same(s.name,query));
    const target = index >= 0 ? rows[index] : exact;
    if (target) choose(target);
    else setOpen(true);
  }
  return (
    <section className="a-hero" aria-label="종목 검색">
      <svg viewBox="0 0 140 100" className="hero-art" aria-hidden="true">
        <rect x="10" y="12" width="106" height="75" rx="12" fill="#fff" />
        <rect x="23" y="24" width="83" height="50" rx="7" fill="#e9f3ff" />
        {[0, 1, 2, 3, 4, 5].map((n) => (
          <g key={n} transform={`translate(${n * 12},${-n * 5})`}>
            <path d="M32 63V43" stroke="#1673f4" />
            <rect
              x="28"
              y="49"
              width="8"
              height="13"
              rx="1"
              fill={n % 2 ? "#1673f4" : "#f16a75"}
            />
          </g>
        ))}
        <circle
          cx="100"
          cy="65"
          r="18"
          fill="#d4eaff"
          fillOpacity=".8"
          stroke="#075bf6"
          strokeWidth="5"
        />
        <path
          d="m113 78 15 15"
          stroke="#075bf6"
          strokeWidth="9"
          strokeLinecap="round"
        />
      </svg>
      <div className="search-area">
        <div
          className="search-wrap"
          onBlur={(e) => {
            if (!e.currentTarget.contains(e.relatedTarget)) { pendingEnter.current = null; setOpen(false); }
          }}
        >
          <form
            className="a-search"
            onSubmit={(e) => {
              e.preventDefault();
              submit();
            }}
          >
            <Icon name="search" />
            <input
              ref={input}
              id="stock-search"
              role="combobox"
              aria-label="종목명 또는 종목코드 검색"
              aria-autocomplete="list"
              aria-expanded={open}
              aria-controls="symbol-options"
              aria-activedescendant={
                open && index >= 0 ? "candidate-" + index : undefined
              }
              maxLength={40}
              autoComplete="off"
              placeholder="종목명·종목코드 검색"
              value={text}
              onFocus={() => setOpen(true)}
              onChange={(e) => {
                pendingEnter.current = null;
                setText(e.target.value);
                select(-1);
                setOpen(true);
              }}
              onCompositionStart={() => compose(true)}
              onCompositionEnd={() => compose(false)}
              onKeyDown={(e) => {
                if (
                  composing ||
                  e.nativeEvent.isComposing ||
                  e.keyCode === 229
                ) {
                  if (e.key === "Enter") e.preventDefault();
                  return;
                }
                if (e.key === "Escape") {
                  pendingEnter.current = null;
                  setOpen(false);
                  select(-1);
                } else if (e.key === "ArrowDown" || e.key === "ArrowUp") {
                  e.preventDefault();
                  setOpen(true);
                  select((i) =>
                    rows.length
                      ? i < 0
                        ? e.key === "ArrowDown"
                          ? 0
                          : rows.length - 1
                        : (i + (e.key === "ArrowDown" ? 1 : -1) + rows.length) %
                          rows.length
                      : -1,
                  );
                } else if (e.key === "Enter") {
                  e.preventDefault();
                  submit();
                }
              }}
            />
            {text && (
              <button
                type="button"
                className="search-clear"
                aria-label="검색 초기화"
                onClick={() => {
                  setText("");
                  select(-1);
                  input.current?.focus();
                }}
              >×</button>
            )}
            <button className="button button-primary">검색</button>
          </form>
          {open && (
            <div className="a-options">
              <b>{query ? "검색 결과" : "추천 검색어"}</b>
              {paper && <select aria-label="검색 시장" value={market} onChange={e => { pendingEnter.current=null; setMarket(e.target.value); select(-1); input.current?.focus(); }}>
                <option value="">전체 시장</option><option>KOSPI</option><option>KOSDAQ</option>
              </select>}
              <div id="symbol-options" role="listbox">
                {!loading &&
                  rows.map((s, i) => (
                    <button
                      type="button"
                      role="option"
                      id={"candidate-" + i}
                      aria-selected={i === index}
                      key={s.code}
                      onMouseDown={(e) => e.preventDefault()}
                      onClick={() => choose(s)}
                    >
                      <strong>{s.name}</strong> <small>{[s.code,s.market,s.product === "COMMON" ? "보통주" : s.product].filter(Boolean).join(" · ")}</small>
                    </button>
                  ))}
              </div>
              <small role="status">
                {loading
                  ? "검색 중…"
                  : needsSearch && loaded && answer.failed
                    ? "검색을 완료하지 못했습니다."
                    : rows.length
                      ? "↑ ↓ 이동 · Enter 선택 · Esc 닫기"
                      : "일치하는 종목이 없습니다."}
              </small>
            </div>
          )}
        </div>
        <div className="a-quick">
          {stocks.length > 0 && <b>빠른 검색</b>}
          {stocks.slice(0, 5).map((s) => (
            <button key={s.code} onClick={() => choose(s)}>
              {s.name}
            </button>
          ))}

        </div>
      </div>
    </section>
  );
}
