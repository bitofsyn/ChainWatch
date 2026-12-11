import { useEffect, useState, type FormEvent } from "react";
import { ApiError, isServerWakingError } from "../api";
import { useAuth } from "../contexts/AuthContext";
import { consumePasswordChanged, navigate, roleHomePath } from "../lib/router";
import { retryWhileWaking } from "../lib/wake";
import type { DemoRole, User } from "../types";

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
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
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
    void enter("form", () => login(username, password));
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
        <p className="login-hint">계정 없이 데모 계정으로 바로 들어갑니다.</p>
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
          <label>
            아이디
            <input
              type="text"
              value={username}
              onChange={(event) => setUsername(event.target.value)}
              autoComplete="username"
              required
            />
          </label>
          <label>
            비밀번호
            <input
              type="password"
              value={password}
              onChange={(event) => setPassword(event.target.value)}
              autoComplete="current-password"
              required
            />
          </label>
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
      </section>
    </div>
  );
}
