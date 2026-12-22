import { displayTime } from "../utils/displayTime";
import Icon, { type IconName } from "../components/Icon";
import { useEffect, useRef, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { useNews, useIndicators } from "../hooks/useInsights";
import {
  fredTargetRange,
  insightNumber,
  reasonLabel,
  safeInsightLink,
  statusLabels,
  trendGeometry,
} from "../utils/insights";
import type { InsightSeries, InsightStatus } from "../utils/insights";
import "../insights.css";

const time = (raw: string | null) => raw ? displayTime(raw, "published") + " KST" : "미제공";
const countries: Record<string, string> = {
  KR: "한국",
  US: "미국",
  JP: "일본",
};
function Source({ url, children }: { url: string; children: React.ReactNode }) {
  const safe = safeInsightLink(url);
  return safe ? (
    <a href={safe} target="_blank" rel="noopener noreferrer">
      {children} ↗
    </a>
  ) : (
    <span>안전한 출처 링크 없음</span>
  );
}
function Badge({ status }: { status: InsightStatus }) {
  if (status === "OK") return null;
  return (
    <span className={`insight-badge state-${status.toLowerCase()}`}>
      {status === "NOT_CONFIGURED"
        ? "미연결"
        : statusLabels[status]}
    </span>
  );
}
function FredNotice() {
  return (
    <>
      <p className="insight-footnote">
        This product uses the FRED® API but is not endorsed or certified by the
        Federal Reserve Bank of St. Louis.
      </p>
      <p className="insight-footnote">
        이 화면 이용에는{" "}
        <Source url="https://fred.stlouisfed.org/docs/api/terms_of_use.html">
          FRED API 이용약관
        </Source>
        이 적용됩니다.
      </p>
    </>
  );
}
function FredRange({ series }: { series: InsightSeries[] }) {
  if (!series.some((s) => s.provider === "FRED" &&
    (s.indicatorId === "us-rate-lower" || s.indicatorId === "us-rate-upper"))) return null;
  const range = fredTargetRange(series);
  return (
    <section
      className="insight-fred-range"
      aria-label="미국 연준 목표금리 범위"
    >
      <div>
        <h2>미국 연준 목표금리 범위</h2>
        <p className="subtitle">
            같은 날짜의 하한과 상한을 비교합니다.
        </p>
      </div>
      <p className={range ? "insight-range-value" : "range-missing"}>
        {range
          ? `${insightNumber(range.lower)}–${insightNumber(range.upper)} %`
          : "범위 미제공"}
      </p>
      <p>
        {range
          ? `기준일 ${range.period}`
          : "하한·상한의 제공 상태는 아래 지표에서 확인하세요."}
      </p>
      {range?.stale && (
        <p role="status">
          마지막 확인값입니다. 최신 목표금리 범위를 보장하지 않습니다.
        </p>
      )}
      <FredNotice />
    </section>
  );
}
function Trend({ series }: { series: InsightSeries }) {
  if (!series.history.length)
    return (
      <div className="insight-chart-empty">
        추세 자료가 연결되면 표시됩니다.
      </div>
    );
  const { coords, path, min, max } = trendGeometry(series.history);
  return (
    <figure className="insight-trend">
      <figcaption>
        최근 관측 추세 <span>{series.unit} · 범위 자동 조정</span>
      </figcaption>
      <svg
        viewBox="0 0 400 130"
        role="img"
        aria-label={`${series.name}, ${series.history[0].period}부터 ${series.history.at(-1)?.period}까지 ${series.history.length}개 관측`}
      >
        <line x1="12" x2="388" y1="24" y2="24" stroke="#e2e8f0" />
        <line x1="12" x2="388" y1="104" y2="104" stroke="#e2e8f0" />
        <path d={path} fill="none" stroke="#3763ba" strokeWidth="2.5" />
        {coords.map((p) => (
          <circle key={p.period} cx={p.x} cy={p.y} r="2.5" fill="#3763ba">
            <title>
              {p.period}: {insightNumber(p.value)} {series.unit}
              {p.preliminary ? " (잠정)" : ""}
            </title>
          </circle>
        ))}
        <text x="12" y="15" fill="#53647e" fontSize="10">
          {insightNumber(max)}
        </text>
        <text x="12" y="121" fill="#53647e" fontSize="10">
          {insightNumber(min)}
        </text>
      </svg>
      <div className="trend-dates">
        <span>{series.history[0].period}</span>
        <span>{series.history.at(-1)?.period}</span>
      </div>
      <details>
        <summary>관측값 표 보기 ({series.history.length}개)</summary>
        <div className="insight-table-wrap">
          <table>
            <caption>
              {series.name} · {series.unit}
            </caption>
            <thead>
              <tr>
                <th>기준 기간</th>
                <th>값</th>
                <th>자료 상태</th>
              </tr>
            </thead>
            <tbody>
              {series.history.map((p) => (
                <tr key={p.period}>
                  <td>{p.period}</td>
                  <td>{insightNumber(p.value)}</td>
                  <td>{p.preliminary ? "잠정" : "제공값"}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </details>
    </figure>
  );
}
function IndicatorCard({ series: s }: { series: InsightSeries }) {
  const changeUnit = s.unit === "%" ? "%p" : s.unit;
  if (s.value === null && s.history.length === 0) {
    return (
      <article className="insight-card insight-unavailable">
        <div className="insight-card-meta">
          <span>
            {countries[s.country]} · {s.provider}
          </span>
          <Badge status={s.status} />
        </div>
        <h2>{s.name}</h2>
        {s.status !== "NOT_CONFIGURED" && <p>{reasonLabel(s.reason) || "자료 없음"}</p>}
        <details className="insight-provenance">
          <summary>지표 정보와 출처</summary>
          <p>{s.description}</p>
          <p>
            {s.seriesId} · {s.frequency} · 단위 {s.unit}
          </p>
          {s.period && <p>기준 {s.period}</p>}
          <Source url={s.sourceUrl}>{s.provider}</Source>
        </details>
      </article>
    );
  }
  return (
    <article className="insight-card">
      <div className="insight-card-meta">
        <span>
          {countries[s.country]} · {s.provider}
        </span>
        <Badge status={s.status} />
      </div>
      <h2>{s.name}</h2>
      <div className="insight-value">
        {insightNumber(s.value)} <span>{s.unit}</span>
      </div>
      <p className="insight-period">
        {s.frequency === "MONTHLY" ? "월간 · 기준 " : "기준 "}{s.period || "자료 없음"}
        {s.history.at(-1)?.preliminary ? " · 잠정값" : ""}
      </p>
      {s.value !== null && (
        <div className="insight-comparison">
          <span>
            직전 관측 대비{" "}
            <strong>
              {s.change !== null && s.change > 0 ? "+" : ""}
              {insightNumber(s.change)} {changeUnit}
            </strong>
          </span>
          <span>
            전년 동기 대비{" "}
            <strong>
              {s.yearAgoChange !== null && s.yearAgoChange > 0 ? "+" : ""}
              {insightNumber(s.yearAgoChange)} {changeUnit}
            </strong>
          </span>
        </div>
      )}
      {s.reason && s.status !== "OK" && s.status !== "NOT_CONFIGURED" && (
        <p className="insight-status-note" role="status">
          {reasonLabel(s.reason)}
          {s.status === "STALE"
            ? " 마지막 확인값이며 최신값을 보장하지 않습니다."
            : ""}
        </p>
      )}
      <Trend series={s} />
      <p className="insight-description">{s.description}</p>
      {s.seriesId === "TRUCKD11" && <FredNotice />}
      <details className="insight-provenance">
        <summary>지표 정보와 출처</summary>
        <dl>
          <dt>제공자</dt>
          <dd>{s.provider}</dd>
          <dt>시계열</dt>
          <dd>{s.seriesId || "미확정"}</dd>
          <dt>발표 시각</dt>
          <dd>{time(s.releasedAt)}</dd>
        </dl>
        <p>
          관측값은 제공자에 의해 수정될 수 있습니다. 과거 발표본 비교는 제공하지
          않습니다.
        </p>
      </details>
      <div className="insight-source">
        <Source url={s.sourceUrl}>공식 원본 · {s.provider}</Source>
      </div>
    </article>
  );
}
function FetchNotice({
  state,
  news = false,
}: {
  state: {
    loading: boolean;
    error: string;
    succeededAt: number | null;
    data: unknown;
    refresh: () => void;
  };
  news?: boolean;
}) {
  const messages: Record<string, string> = {
    EXPIRED: "보관 기간이 끝나 데이터를 비웠습니다. 새로 조회해 주세요.",
    RELOAD_CONFIRM:
      "새로고침 후에는 결과를 복원하지 않습니다. 다시 조회해 주세요.",
    LOCAL_COOLDOWN:
      "잠시 후 다시 조회해 주세요.",
  };
  return (
    <div className="insight-fetch-state" aria-live="polite">
      {state.loading && !!state.data && <p>기존 결과를 갱신하고 있습니다.</p>}
      {state.error && (
        <p role="alert">
          {!!state.data && "이전 결과를 표시합니다. "}
          {messages[state.error] || reasonLabel(state.error)}
          {news && !state.succeededAt
            ? " 검색 조건이나 제공 상태를 확인하세요."
            : ""}
        </p>
      )}
      <button
        className="button button-quiet"
        disabled={state.loading}
        onClick={state.refresh}
      >
        {state.loading ? "조회 중…" : "새로 조회"}
      </button>
    </div>
  );
}
function Indicators({
  group,
  country,
  months,
}: {
  group: string;
  country: string;
  months: number;
}) {
  const state = useIndicators(group, country, months);
  const data =
    state.error && state.data
      ? state.data.map((s) =>
          s.value !== null ? { ...s, status: "STALE" as const } : s,
        )
      : state.data;
  return (
    <>
      <FetchNotice state={state} />
      {!data ? (
        state.loading || state.error ? null : (
          <p className="insight-quiet">
            선택한 조건의 지표를 아직 조회하지 않았습니다.
          </p>
        )
      ) : !data.length ? (
        <p className="insight-quiet">선택한 국가에 등록된 지표가 없습니다.</p>
      ) : (
        <>
          <FredRange series={data} />
          <div className="insight-grid">
            {data.map((s) => (
              <IndicatorCard key={s.indicatorId} series={s} />
            ))}
          </div>
        </>
      )}
    </>
  );
}
function NewsResults({
  provider,
  region,
  topic,
}: {
  provider: string;
  region: string;
  topic: string;
}) {
  const state = useNews(provider, region, topic),
    data = state.data;
  return (
    <section className="insight-news">
      <div className="section-heading">
        <h2>
          {provider === "NAVER"
            ? "NAVER 경제 뉴스"
            : "Google News 경제 뉴스"}
        </h2>
        {data && data.items.length > 0 && (state.error || data.status !== "OK") && (
          <Badge
            status={state.error && state.succeededAt ? "STALE" : data.status}
          />
        )}
      </div>
      <FetchNotice state={state} news />
      {data && (
        <>
          {data.reason && data.status !== "OK" && data.status !== "NOT_CONFIGURED" && <p className="subtitle" role="status">{reasonLabel(data.reason)}</p>}
          {!data.items.length ? (
            <div className="insight-news-empty">
              <span aria-hidden="true">▤</span>
              <h3>
                {data.status === "OK"
                  ? "검색 결과가 없습니다"
                  : data.status === "NOT_CONFIGURED"
                    ? "뉴스 공급자 미연결"
                    : data.status === "UNSUPPORTED"
                      ? "현재 미지원 제공자"
                      : data.status === "UNAVAILABLE"
                        ? "뉴스 조회 실패"
                        : "표시할 뉴스가 없습니다"}
              </h3>
              <Source
                url={
                  provider === "NAVER"
                    ? "https://news.naver.com/section/101"
                    : "https://news.google.com/"
                }
              >
                제공자에서 직접 확인
              </Source>
            </div>
          ) : (
            <ol className="insight-articles">
              {data.items.map((a) => (
                <li key={a.newsId}>
                  <Source url={a.sourceUrl}>{a.title}</Source>
                  <p>
                    {a.publisher || "언론사 미제공"} · 발행 {time(a.publishedAt)} · {a.provider}
                  </p>
                </li>
              ))}
            </ol>
          )}
        </>
      )}
    </section>
  );
}
const defaults = {
  tab: "news",
  country: "ALL",
  months: 12,
  provider: "NAVER",
  region: "KR",
  topic: "ECONOMY",
};
let selection = { ...defaults };
window.addEventListener("auth-change", () => {
  selection = { ...defaults };
});
export default function MarketInsights() {
  const [params, setParams] = useSearchParams();
  const selected = params.get("tab");
  const tab =
    selected && ["news", "macro", "risk"].includes(selected)
      ? selected
      : selection.tab;
  const setTab = (v: string) => setParams({ tab: v }, { replace: true });
  const [country, setCountry] = useState(selection.country),
    [months, setMonths] = useState(selection.months),
    [provider, setProvider] = useState(selection.provider),
    [region, setRegion] = useState(selection.region),
    [topic, setTopic] = useState(selection.topic);
  useEffect(() => {
    selection = { tab, country, months, provider, region, topic };
  }, [tab, country, months, provider, region, topic]);
  const tabs = [
    { id: "news", label: "경제 뉴스" },
    { id: "macro", label: "거시경제" },
    { id: "risk", label: "시장 위험" },
  ];
  const refs = useRef<(HTMLButtonElement | null)[]>([]);
  return (
    <main id="content" className="page insights-page">
      <div className="insights-layout">
        <div className="insights-body">
          <div className="page-heading">
            <h1>경제 인사이트</h1>
          </div>
          <div
            className="insight-tabs"
            role="tablist"
            aria-label="인사이트 분류"
          >
            {tabs.map((t, i) => (
              <button
                key={t.id}
                ref={(el) => {
                  refs.current[i] = el;
                }}
                id={`tab-${t.id}`}
                role="tab"
                aria-selected={tab === t.id}
                aria-controls="insight-panel"
                tabIndex={tab === t.id ? 0 : -1}
                onClick={() => setTab(t.id)}
                onKeyDown={(e) => {
                  let n = i;
                  if (e.key === "ArrowRight") n = (i + 1) % 3;
                  else if (e.key === "ArrowLeft") n = (i + 2) % 3;
                  else if (e.key === "Home") n = 0;
                  else if (e.key === "End") n = 2;
                  else return;
                  e.preventDefault();
                  setTab(tabs[n].id);
                  refs.current[n]?.focus();
                }}
              >
                <Icon name={t.id as IconName} />
                {t.label}
              </button>
            ))}
          </div>
          <section
            id="insight-panel"
            role="tabpanel"
            aria-labelledby={`tab-${tab}`}
          >
            <div className="insight-filters">
              {tab === "news" ? (
                <>
                  <label>
                    제공자
                    <select
                      value={provider}
                      onChange={(e) => setProvider(e.target.value)}
                    >
                      <option value="NAVER">NAVER</option>
                      <option value="GOOGLE">Google News</option>
                    </select>
                  </label>
                  <label>
                    검색 범위
                    <select
                      value={region}
                      onChange={(e) => setRegion(e.target.value)}
                    >
                      <option value="KR">국내</option>
                      <option value="GLOBAL">해외</option>
                    </select>
                  </label>
                  <label>
                    경제 주제
                    <select
                      value={topic}
                      onChange={(e) => setTopic(e.target.value)}
                    >
                      <option value="ECONOMY">경제 전반</option>
                      <option value="RATES">금리</option>
                      <option value="JOBS">고용</option>
                      <option value="TRADE">무역</option>
                    </select>
                  </label>
                </>
              ) : (
                <>
                  <label>
                    국가
                    <select
                      value={country}
                      onChange={(e) => setCountry(e.target.value)}
                    >
                      <option value="ALL">전체 국가</option>
                      <option value="KR">한국</option>
                      <option value="US">미국</option>
                      <option value="JP">일본</option>
                    </select>
                  </label>
                  <label>
                    추세 기간
                    <select
                      value={months}
                      onChange={(e) => setMonths(Number(e.target.value))}
                    >
                      <option value={6}>최근 6개월</option>
                      <option value={12}>최근 12개월</option>
                      <option value={24}>최근 24개월</option>
                    </select>
                  </label>
                </>
              )}
            </div>
            {tab === "news" ? (
              <NewsResults provider={provider} region={region} topic={topic} />
            ) : (
              <Indicators group={tab} country={country} months={months} />
            )}
          </section>
          <details className="insight-intro"><summary>경제 자료 이용 기준</summary>
            <p>통계는 발표 후 수정될 수 있습니다. 지표는 투자 권유나 매매 신호가 아닙니다.</p>
          </details>
        </div>
      </div>
    </main>
  );
}
