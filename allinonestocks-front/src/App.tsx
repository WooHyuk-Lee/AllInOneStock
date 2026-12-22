import api from "./api/axios";
import { serviceView, type ServiceView } from "./api/service";
import LegacyRecovery from "./components/LegacyRecovery";
import { lazy, Suspense, useEffect, useState } from "react";
import {
  BrowserRouter,
  Routes,
  Route,
  Navigate,
} from "react-router-dom";
import AppHeader from "./components/AppHeader";
import OrderRecovery from "./components/OrderRecovery";
import { useSession } from "./hooks/useSession";
import "./style-a.css";
import Market from "./pages/MainPage";
const Detail = lazy(() => import("./pages/StockDetailPage"));
const Paper = lazy(() => import("./pages/PaperPage"));
const Kis = lazy(() => import("./pages/KisReadOnly"));
const Insights = lazy(() => import("./pages/MarketInsights"));
const Assets = lazy(() => import("./pages/MyPage"));
const History = lazy(() => import("./pages/OrderHistory"));
const Login = lazy(() => import("./pages/Login"));
const Signup = lazy(() => import("./pages/Signup"));
function Shell() {
  const session = useSession();
  const [surface, setSurface] = useState<ServiceView | null>(null);
  const [failed, setFailed] = useState(false);
  const [attempt, retry] = useState(0);
  useEffect(() => {
    const request = new AbortController();
    api.get("/service", { signal: request.signal }).then(({data}) => {
      if (!request.signal.aborted) setSurface(serviceView(data));
    }).catch(() => { if (!request.signal.aborted) setFailed(true); });
    return () => request.abort();
  }, [attempt]);
  if (!surface) return <main id="content" className="page panel" role="status">
    {failed ? <>서비스 구성을 확인할 수 없습니다. <button className="button" onClick={() => {
      setFailed(false); retry(n => n + 1);
    }}>다시 확인</button></> : "서비스를 확인하는 중입니다."}
  </main>;
  const paper = surface.mode === "PAPER";
  return (
    <>
      <AppHeader surface={surface} />
      <div className="a-shell" key={session || "anonymous"}>
        {paper ? session && <LegacyRecovery /> : <OrderRecovery />}
        <Suspense
          fallback={
            <main id="content" className="panel empty-state" role="status">
              화면을 불러오는 중입니다.
            </main>
          }
        >
          <Routes key={surface.mode}>
            <Route path="/" element={<Navigate replace to="/main" />} />
            <Route path="/main" element={<Market paper={paper} />} />
            <Route
              path="/stock/:stockCode"
              element={paper ? <Paper source={surface.source} view="detail" /> : <Detail />}
            />
            <Route path="/paper" element={paper ? <Paper source={surface.source} view="detail" /> : <Navigate replace to="/main" />} />
            <Route
              path="/mypage"
              element={paper ? <Paper source={surface.source} view="assets" /> : <Assets />}
            />
            <Route
              path="/orders"
              element={paper ? <Paper source={surface.source} view="history" /> : <History />}
            />
            <Route path="/insights" element={<Insights />} />
            <Route path="/kis" element={<Kis />} />
            <Route path="/login" element={<Login paper={paper} />} />
            <Route path="/signup" element={<Signup paper={paper} />} />
          </Routes>
        </Suspense>
      </div>
    </>
  );
}
export default function App() {
  return (
    <BrowserRouter>
      <Shell />
    </BrowserRouter>
  );
}
