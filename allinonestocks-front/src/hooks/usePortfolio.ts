import { useEffect, useState } from "react";
import { getToken } from "../api/auth";
import api from "../api/axios";
import type { Portfolio } from "../types/trading";
import { useSession } from "./useSession";
export function usePortfolio() {
  const token = useSession();
  const [state, setState] = useState<{
    token: string | null;
    data: Portfolio | null;
    error: string;
  }>({ token: null, data: null, error: "" });
  const [refresh, setRefresh] = useState(0);
  useEffect(() => {
    if (!token) return;
    let active = true,
      running = false;
    const load = async () => {
      if (running) return;
      running = true;
      try {
        const result = await api.get<Portfolio>("/user/portfolio");
        if (active && getToken() === token)
          setState({ token, data: result.data, error: "" });
      } catch {
        if (active && getToken() === token)
          setState({
            token,
            data: null,
            error:
              "자산을 조회하지 못했습니다. 로그인 상태와 연결을 확인해 주세요.",
          });
      } finally {
        running = false;
      }
    };
    void load();
    const timer = window.setInterval(load, 5000);
    window.addEventListener("order-intent", load);
    return () => {
      active = false;
      clearInterval(timer);
      window.removeEventListener("order-intent", load);
    };
  }, [token, refresh]);
  const current =
    state.token === token && token ? state : { data: null, error: "" };
  return {
    ...current,
    loading: !!token && !current.data && !current.error,
    loggedIn: !!token,
    reload: () => setRefresh((v) => v + 1),
  };
}
