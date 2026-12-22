import { useState, type FormEvent } from "react";
import api from "../api/axios";
import { Link, useLocation, useNavigate } from "react-router-dom";
export default function Signup({paper}: {paper: boolean}) {
  const [email, setEmail] = useState(""),
    [nickname, setNickname] = useState(""),
    [password, setPassword] = useState(""),
    [error, setError] = useState(""),
    [busy, setBusy] = useState(false);
  const navigate = useNavigate();
  const location = useLocation();
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (busy) return;
    setBusy(true);
    setError("");
    try {
      await api.post("/auth/signup", { email, password, nickname });
      navigate("/login", { replace: true, state: { signedUp: true, returnTo: location.state?.returnTo } });
    } catch {
      setError(
        "가입을 완료하지 못했습니다. 이미 사용 중인 이메일인지 확인하고 다시 시도해 주세요.",
      );
    } finally {
      setBusy(false);
    }
  };
  return (
    <main id="content" className="auth-layout">
      <section className="auth-intro">
        <p className="auth-title">
          나의 첫 모의 투자,
          <br />
          여기서 시작하세요.
        </p>
        <p>
          {paper ? "가입 후 원하는 시점에 모의투자 계좌를 발급할 수 있습니다." : "가입하면 DEMO 가상 투자금이 지급됩니다."}
          <br />
          실제 입금이나 증권 계좌 연결은 필요하지 않습니다.
        </p>
      </section>
      <section className="panel auth-form">
        <h1>회원가입</h1>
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
              required
              value={email}
              onChange={(e) => setEmail(e.target.value)}
              placeholder="name@example.com"
              autoComplete="username"
            />
          </label>
          <label className="field" htmlFor="nickname">
            닉네임
            <input
              id="nickname"
              required
              value={nickname}
              onChange={(e) => setNickname(e.target.value)}
              placeholder="사용할 닉네임"
              autoComplete="nickname"
            />
          </label>
          <label className="field" htmlFor="password">
            비밀번호
            <input
              id="password"
              type="password"
              required
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              placeholder="비밀번호를 입력하세요"
              autoComplete="new-password"
            />
          </label>
          <button className="button button-primary button-wide" disabled={busy}>
            {busy ? "가입 중..." : "회원가입"}
          </button>
        </form>
        <p className="auth-links">
          이미 계정이 있나요? <Link to="/login" state={{ returnTo: location.state?.returnTo }}>로그인</Link>
        </p>
      </section>
    </main>
  );
}
