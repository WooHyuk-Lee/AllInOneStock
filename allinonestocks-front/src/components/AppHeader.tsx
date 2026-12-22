import type { ServiceView } from "../api/service";
import { Link, useLocation, useNavigate } from "react-router-dom";
import { clearToken } from "../api/auth";
import { useSession } from "../hooks/useSession";
import Icon, { type IconName } from "./Icon";
const links: [string, string, IconName][] = [
  ["/main", "주식 시장", "market"],
  ["/mypage", "내 자산", "assets"],
  ["/orders", "거래 내역", "history"],
  ["/insights", "경제 인사이트", "insights"],
];
export default function AppHeader({surface}: {surface: ServiceView}) {
  const token = useSession(),
    nav = useNavigate(),
    { pathname, search } = useLocation();
  const synthetic = surface.mode === "DEMO" || surface.source === "SYNTHETIC";
  const detail = pathname.startsWith("/stock/") || pathname === "/paper";
  const menu = (mobile: boolean) => (
    <nav
      aria-label={mobile ? "모바일 주요 메뉴" : "주요 메뉴"}
      className={mobile ? "a-bottom" : "a-nav"}
    >
      {links.map(([url, label, icon]) => {
        const inMarketDetail = url === "/main" && detail;
        const current = pathname.replace(/\/$/, "") === url;
        return (
          <Link
            key={url}
            to={url}
            aria-current={current ? "page" : inMarketDetail ? "location" : undefined}
            className={current || inMarketDetail ? "active" : undefined}
          >
            <Icon name={icon} />
            {label}
          </Link>
        );
      })}
    </nav>
  );
  return (
    <>
      <a className="skip-link" href="#content">
        본문으로 건너뛰기
      </a>
      <header className="a-header">
        <div className="a-header-inner">
          <div className="brand-group">
            <Link to="/main" className="a-brand">
              <span aria-hidden="true" className="a-logo">
                <i />
                <i />
                <i />
              </span>
              AllInOneStock
            </Link>
            <span className="service-label" aria-label="시세 출처와 투자 환경">
              <b>{surface.mode}</b>
              <span>{synthetic ? "합성 시세" : "KIS 시세 · 모의투자"}</span>
            </span>
          </div>
          {menu(false)}
          {token ? (
            <button
              className="button"
              onClick={() => {
                clearToken();
                nav("/login");
              }}
            >
              로그아웃
            </button>
          ) : pathname === "/login" ? null : (
            <Link
              className="button button-primary"
              to="/login"
              state={pathname !== "/signup" ? { returnTo: pathname + search } : undefined}
            >
              로그인
            </Link>
          )}
        </div>
      </header>
      {menu(true)}
    </>
  );
}
