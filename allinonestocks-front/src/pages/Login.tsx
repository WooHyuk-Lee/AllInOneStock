import { setToken } from "../api/auth";
import { useState, type FormEvent } from "react";
import api from "../api/axios";
import { Link, useLocation, useNavigate } from "react-router-dom";
export default function Login({paper}: {paper: boolean}) {
  const [email, setEmail] = useState(""),
    [password, setPassword] = useState(""),
    [error, setError] = useState(""),
    [busy, setBusy] = useState(false);
  const navigate = useNavigate(),
    location = useLocation();
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (busy) return;
    setBusy(true);
    setError("");
    try {
      const r = await api.post<string>("/auth/login", { email, password });
      setToken(r.data);
      const destination = location.state?.returnTo;
      navigate(typeof destination === "string" && /^\/(main|mypage|orders|insights|paper|kis|stock\/[A-Za-z0-9]{6})(\?[^#]*)?$/.test(destination) ? destination : "/main", { replace: true });
    } catch {
      setError(
        "로그인하지 못했습니다. 이메일·비밀번호와 연결 상태를 확인해 주세요.",
      );
    } finally {
      setBusy(false);
    }
  };
  return (
    <main id="content" className="auth-layout">
      <section className="auth-intro">
        <p className="auth-title">
          투자의 흐름을,
          <br />
          한곳에서 경험하세요.
        </p>
        <p>가상 자금으로 투자하고 내 자산의 변화를 확인하세요.</p>
      </section>
      <section className="panel auth-form">
        <h1>로그인</h1>
        {location.state?.signedUp && (
          <p className="notice notice-success" role="status">
            {paper ? "가입이 완료되었습니다. 로그인 후 모의투자 계좌를 신청하세요." : "가입이 완료되었습니다. DEMO 가상계좌를 확인하세요."}
          </p>
        )}
        {error && (
          <p className="notice notice-error" role="alert">
            {error}
          </p>
        )}
        <form className="form-stack" onSubmit={submit}>
          <label className="field" htmlFor="email">
            이메일
            <input
              id="email"
              type="email"
              value={email}
              onChange={(e) => setEmail(e.target.value)}
              placeholder="name@example.com"
              autoComplete="username"
              required
            />
          </label>
          <label className="field" htmlFor="password">
            비밀번호
            <input
              id="password"
              type="password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              placeholder="비밀번호를 입력하세요"
              autoComplete="current-password"
              required
            />
          </label>
          <button className="button button-primary button-wide" disabled={busy}>
            {busy ? "로그인 중..." : "로그인하기"}
          </button>
        </form>
        <p className="auth-links">
          처음 방문하셨나요? <Link to="/signup" state={{ returnTo: location.state?.returnTo }}>회원가입</Link>
        </p>
        <p className="fine-print">
          새로고침 후에는 재로그인이 필요합니다.
          <br />
          미확정 주문은 원래 계정으로 로그인하면 복원됩니다.
        </p>
      </section>
    </main>
  );
}
