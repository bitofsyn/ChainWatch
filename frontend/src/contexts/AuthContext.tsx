import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useState,
  type ReactNode
} from "react";
import {
  ApiError,
  demoLogin as demoLoginApi,
  fetchMe,
  isServerWakingError,
  login as loginApi,
  logoutSession,
  LOGOUT_EVENT
} from "../api";
import { retryWhileWaking } from "../lib/wake";
import { clearTokens, getRefreshToken, getSessionEpoch, hasTokens, startSession } from "../lib/auth";
import type { DemoRole, User } from "../types";

interface AuthContextValue {
  /** 로그인된 사용자. jwt-enabled=false 개발 모드에서 비로그인 시 null(익명)이며 API는 공개다. */
  user: User | null;
  /** 초기 /me 확인이 끝나기 전에는 "loading". 가드/리다이렉트는 ready 이후에만 판단할 것. */
  status: "loading" | "ready";
  isAdmin: boolean;
  /** 이벤트 처리·AI 분석 요청 등 운영 작업 가능 여부(관리자·분석가). 조회자는 false. */
  canOperate: boolean;
  /** 둘러보기: 비밀번호 없이 데모 계정으로 들어온다. */
  demoLogin: (role: DemoRole) => Promise<User>;
  login: (username: string, password: string) => Promise<User>;
  logout: () => Promise<void>;
  /** 서버 호출 없이 현재 브라우저의 토큰과 사용자 상태만 지운다. */
  clearSession: () => void;
}

const AuthContext = createContext<AuthContextValue | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<User | null>(null);
  const [status, setStatus] = useState<"loading" | "ready">(hasTokens() ? "loading" : "ready");

  // 토큰이 있으면 /me로 세션 복원. 401(만료·개발 모드 익명)은 조용히 익명 처리.
  useEffect(() => {
    let active = true;
    if (!hasTokens()) {
      return;
    }
    const epoch = getSessionEpoch();
    // 서버가 깨어나는 중이면 기다렸다 다시 확인한다. 세션이 실제로 거절됐을 때(401)만 토큰을 지운다.
    // 일시적인 503·네트워크 오류로 지우면 새로고침 한 번에 유효한 세션을 잃는다.
    retryWhileWaking(fetchMe, { isWaking: isServerWakingError })
      .then((me) => {
        if (active) {
          setUser(me);
        }
      })
      .catch((error: unknown) => {
        // 확인하는 사이 새로 로그인했다면 그 세션의 토큰은 건드리지 않는다.
        if (active && error instanceof ApiError && error.status === 401 && getSessionEpoch() === epoch) {
          clearTokens();
        }
      })
      .finally(() => {
        if (active) {
          setStatus("ready");
        }
      });
    return () => {
      active = false;
    };
  }, []);

  // requestJson이 리프레시 실패로 세션을 정리했을 때 전역 상태를 동기화한다.
  useEffect(() => {
    const onLogout = () => setUser(null);
    window.addEventListener(LOGOUT_EVENT, onLogout);
    return () => window.removeEventListener(LOGOUT_EVENT, onLogout);
  }, []);

  const login = useCallback(async (username: string, password: string) => {
    const result = await loginApi(username, password);
    startSession(result.accessToken, result.refreshToken);
    setUser(result.user);
    return result.user;
  }, []);

  const demoLogin = useCallback(async (role: DemoRole) => {
    const result = await demoLoginApi(role);
    startSession(result.accessToken, result.refreshToken);
    setUser(result.user);
    return result.user;
  }, []);
  const logout = useCallback(async () => {
    const refreshToken = getRefreshToken();
    if (refreshToken) {
      // 서버 폐기는 최선 노력: 실패해도 로컬 세션은 지운다
      try {
        await logoutSession(refreshToken);
      } catch {
        // ignore
      }
    }
    clearTokens();
    setUser(null);
  }, []);
  const clearSession = useCallback(() => {
    clearTokens();
    setUser(null);
  }, []);

  const value = useMemo<AuthContextValue>(
    () => ({
      user,
      status,
      isAdmin: user?.role === "ADMIN",
      canOperate: user?.role === "ADMIN" || user?.role === "ANALYST",
      demoLogin,
      login,
      logout,
      clearSession
    }),
    [user, status, demoLogin, login, logout, clearSession]
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthContextValue {
  const context = useContext(AuthContext);
  if (!context) {
    throw new Error("useAuth must be used within AuthProvider");
  }
  return context;
}
