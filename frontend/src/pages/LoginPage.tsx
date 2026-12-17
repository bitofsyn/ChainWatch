import { useEffect, useState, type FormEvent } from "react";
import { ApiError, isServerWakingError } from "../api";
import { useAuth } from "../contexts/AuthContext";
import { consumePasswordChanged, navigate, roleHomePath } from "../lib/router";
import { retryWhileWaking } from "../lib/wake";
import type { DemoRole, User } from "../types";
import { submitPasswordResetRequest } from "../api";
import { getRememberedUsername, setRememberedUsername } from "../lib/rememberedUsername";

/** 깨어 있는 서버는 1초 안에 답한다. 이보다 오래 걸리면 서버를 깨우는 중이라고 알린다. */
const SLOW_RESPONSE_NOTICE_SEC = 3;

interface LoginPageProps {
  /** 로그인 성공 후 복귀할 해시 경로. "/"이면 역할별 첫 화면으로 보낸다. */
  nextPath: string;
}

const ROLE_GUIDE: { role: string; summary: string; tasks: string }[] = [
  {
    role: "조회자",
    summary: "준법감시인·감사. 현황과 처리 근거를 확인합니다.",
    tasks: "대시보드, 이상 거래와 탐지 근거, 처리 이력, 적용 중인 탐지 규칙을 볼 수 있습니다."
  },
  {
    role: "분석가",
    summary: "이상거래 모니터링 담당자. 작업 큐에서 이벤트를 맡아 처리합니다.",
    tasks: "근거·거래·지갑의 거래 상대를 확인하고 접수 → 조사중 → 해결·오탐으로 종결하며, 오탐 지갑은 예외로 제안합니다."
  },
  {
    role: "관리자",
    summary: "리스크팀 리드. 탐지 기준과 운영을 책임집니다.",
    tasks: "탐지 임계값과 자사 입출금 지갑·관심 주소, 예외 승인, 블록 수집과 알림, 사용자 계정과 감사 로그를 관리합니다."
  }
];

export function LoginPage({ nextPath }: LoginPageProps) {
  const { login, demoLogin } = useAuth();
  const remembered = getRememberedUsername();
  const [username, setUsername] = useState(remembered);
  const [password, setPassword] = useState("");
  const [showPassword, setShowPassword] = useState(false);
  const [rememberUsername, setRememberUsername] = useState(remembered !== "");
  const [resetOpen, setResetOpen] = useState(false);
  const [resetBusy, setResetBusy] = useState(false);
  const [resetDone, setResetDone] = useState(false);
  const [resetError, setResetError] = useState<string | null>(null);
  const [busy, setBusy] = useState<"form" | DemoRole | null>(null);
  const [busySince, setBusySince] = useState<number | null>(null);
  const [now, setNow] = useState(() => Date.now());
  const [error, setError] = useState<string | null>(null);
  const [passwordChanged] = useState(() => consumePasswordChanged());

  // 응답을 기다리는 동안 1초마다 경과 시간을 갱신해, 잠든 서버를 깨우는 1~2분 동안 화면이 멈춘 듯 보이지 않게 한다.
  useEffect(() => {
    if (busySince == null) {
      return undefined;
    }
    const timer = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(timer);
  }, [busySince]);

  const elapsedSec = busySince == null ? 0 : Math.max(0, Math.floor((now - busySince) / 1000));
  const waking = busy != null && elapsedSec >= SLOW_RESPONSE_NOTICE_SEC;

  function goAfterLogin(user: User) {
    // 특정 화면에서 로그인으로 밀려온 경우 그 화면으로, 아니면 역할별 첫 화면으로 보낸다.
    navigate(nextPath !== "/" ? nextPath : roleHomePath(user.role));
  }

  function describeFailure(cause: unknown, demo: boolean) {
    if (cause instanceof ApiError && cause.status === 401) {
      return demo
        ? "둘러보기가 비활성화되어 있습니다. 발급받은 계정으로 로그인해주세요."
        : "아이디 또는 비밀번호가 올바르지 않습니다.";
    }
    if (cause instanceof ApiError && cause.serverCode === "LOGIN_RATE_LIMITED") {
      const wait = cause.retryAfterSeconds == null
        ? "잠시"
        : cause.retryAfterSeconds < 60 ? `${cause.retryAfterSeconds}초` : `약 ${Math.ceil(cause.retryAfterSeconds / 60)}분`;
      return `로그인 시도가 너무 많아 잠시 제한되었습니다. ${wait} 뒤에 다시 시도해주세요.`;
    }
    return "서버에 연결하지 못했습니다. 서버가 깨어나는 중일 수 있으니 1~2분 뒤 다시 시도해주세요.";
  }

  /** 서버가 깨어나는 중이면 준비될 때까지 다시 시도하고, 들어가면 다음 화면으로 보낸다. */
  async function enter(kind: "form" | DemoRole, attempt: () => Promise<User>) {
    const startedAt = Date.now();
    setBusy(kind);
    setBusySince(startedAt);
    setNow(startedAt);
    setError(null);
    try {
      goAfterLogin(await retryWhileWaking(attempt, { isWaking: isServerWakingError }));
    } catch (cause) {
      setError(describeFailure(cause, kind !== "form"));
    } finally {
      setBusy(null);
      setBusySince(null);
    }
  }

  function handleSubmit(event: FormEvent) {
    event.preventDefault();
    setRememberedUsername(username, rememberUsername);
    void enter("form", () => login(username.trim(), password));
  }

  async function handleReset(event: FormEvent) {
    event.preventDefault();
    if (resetBusy) return;
    setResetBusy(true);
    setResetError(null);
    try { await submitPasswordResetRequest(username.trim()); setResetDone(true); }
    catch { setResetError("요청을 처리하지 못했습니다. 잠시 후 다시 시도해주세요."); }
    finally { setResetBusy(false); }
  }

  function handleDemo(role: DemoRole) {
    void enter(role, () => demoLogin(role));
  }

  function busyLabel(kind: "form" | DemoRole, idle: string, working: string) {
    if (busy !== kind) {
      return idle;
    }
    return waking ? `서버 깨우는 중… ${elapsedSec}초` : working;
  }

  const wakingNotice = waking ? (
    <p className="banner info" role="status">
      무료 서버가 잠들어 있어 깨우는 중입니다. 처음 접속은 1~2분 걸리며, 준비되면 자동으로 들어갑니다.
    </p>
  ) : null;

  return (
    <div className="login-layout">
      <section className="login-intro">
        <p className="eyebrow">Exchange on-chain monitoring</p>
        <h1>거래소 온체인 이상거래 관제</h1>
        <p className="page-lede">
          가상자산 거래소의 이상거래 모니터링 담당자가 이더리움에서 자사 입출금 지갑·제재 주소·관심 주소가
          얽힌 위험 거래를 놓치지 않도록 돕습니다. 규칙이 탐지 근거를 남기고, 담당자는 근거를 확인해 처리한 뒤
          사유를 기록합니다. 로그인한 역할에 따라 할 수 있는 일이 달라집니다.
        </p>
        <dl className="role-guide">
          {ROLE_GUIDE.map((item) => (
            <div key={item.role} className="role-guide-item">
              <dt>
                {item.role}
                <span>{item.summary}</span>
              </dt>
              <dd>{item.tasks}</dd>
            </div>
          ))}
        </dl>
      </section>

      <section className="glass-card login-card">
        <h2>둘러보기</h2>
        <p className="login-hint">
          계정 없이 데모 계정으로 바로 들어갑니다. 체험용으로 복사한 최근 탐지 데이터를 쓰므로 분석가로 상태를 바꾸거나
          코멘트를 남겨도 실제 데이터에는 반영되지 않으며, 매일 오전 4시에 초기화됩니다.
        </p>
        <div className="demo-actions">
          <button
            type="button"
            className="primary-button"
            onClick={() => handleDemo("VIEWER")}
            disabled={busy != null}
          >
            {busyLabel("VIEWER", "조회자로 둘러보기", "들어가는 중…")}
          </button>
          <button
            type="button"
            className="ghost-button"
            onClick={() => handleDemo("ANALYST")}
            disabled={busy != null}
          >
            {busyLabel("ANALYST", "분석가로 둘러보기", "들어가는 중…")}
          </button>
        </div>
        {busy !== "form" ? wakingNotice : null}

        <div className="login-divider">
          <span>계정으로 로그인</span>
        </div>

        <form className="login-form" onSubmit={handleSubmit}>
          {passwordChanged ? (
            <div className="banner success" role="status">
              비밀번호가 변경되었습니다. 새 비밀번호로 다시 로그인해주세요.
            </div>
          ) : null}
          <label htmlFor="login-username">
            아이디
            <input
              id="login-username"
              type="text"
              value={username}
              onChange={(event) => setUsername(event.target.value)}
              autoComplete="username"
              required
            />
          </label>
          <label htmlFor="login-password">
            비밀번호
            <span className="password-input-wrap">
              <input id="login-password" type={showPassword ? "text" : "password"} value={password}
                onChange={(event) => setPassword(event.target.value)} autoComplete="current-password" required />
              <button type="button" className="password-visibility" onClick={() => setShowPassword((v) => !v)}
                aria-label={`비밀번호 ${showPassword ? "숨기기" : "표시"}`} aria-pressed={showPassword}>
                {showPassword ? "숨기기" : "보기"}
              </button>
            </span>
          </label>
          <div className="login-options">
            <label className="checkbox-label"><input type="checkbox" checked={rememberUsername}
              onChange={(event) => { setRememberUsername(event.target.checked); if (!event.target.checked) setRememberedUsername("", false); }} /> 아이디 기억하기</label>
            <button type="button" className="text-button" onClick={() => { setResetOpen(true); setResetDone(false); setResetError(null); }}>
              비밀번호를 잊으셨나요?
            </button>
          </div>
          {busy === "form" ? wakingNotice : null}
          {error ? (
            <div className="banner error" role="alert">
              {error}
            </div>
          ) : null}
          <button type="submit" className="ghost-button" disabled={busy != null}>
            {busyLabel("form", "로그인", "확인 중…")}
          </button>
        </form>
        <p className="login-hint">관리자 계정은 둘러보기로 제공하지 않습니다.</p>
        {resetOpen ? <div className="dialog-backdrop" role="presentation">
          <section className="password-dialog panel-card" role="dialog" aria-modal="true" aria-labelledby="reset-title">
            <div className="section-head"><div><p className="eyebrow">계정 복구</p><h2 id="reset-title">비밀번호 초기화 요청</h2></div>
              <button type="button" className="ghost-button" onClick={() => setResetOpen(false)} disabled={resetBusy}>닫기</button></div>
            {resetDone ? <div className="banner success" role="status">계정이 유효한 경우 관리자에게 요청이 전달됩니다. 관리자에게 별도 채널로 본인 확인을 요청해주세요.</div> :
              <form className="login-form" onSubmit={handleReset}>
                <label htmlFor="reset-username">아이디<input id="reset-username" value={username}
                  onChange={(event) => setUsername(event.target.value)} autoComplete="username" required /></label>
                <p className="login-hint">보안을 위해 계정 존재 여부는 안내하지 않습니다.</p>
                {resetError ? <div className="banner error" role="alert">{resetError}</div> : null}
                <button className="primary-button" disabled={resetBusy}>{resetBusy ? "요청 중…" : "초기화 요청"}</button>
              </form>}
          </section>
        </div> : null}
      </section>
    </div>
  );
}
