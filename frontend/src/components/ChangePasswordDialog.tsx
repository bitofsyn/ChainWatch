import { useEffect, useId, useState, type FormEvent } from "react";
import { ApiError, changeMyPassword } from "../api";
import { useAuth } from "../contexts/AuthContext";
import { markExplicitLogout, markPasswordChanged, navigate } from "../lib/router";
import {
  PASSWORD_MAX_LENGTH,
  PASSWORD_MIN_LENGTH,
  describePasswordChangeError,
  validatePasswordChange
} from "../lib/password";

interface ChangePasswordDialogProps {
  open: boolean;
  onClose: () => void;
  required?: boolean;
}

interface PasswordFieldProps {
  id: string;
  label: string;
  value: string;
  autoComplete: string;
  onChange: (value: string) => void;
}

function PasswordField({ id, label, value, autoComplete, onChange }: PasswordFieldProps) {
  const [visible, setVisible] = useState(false);
  return (
    <label htmlFor={id}>
      <span>{label}</span>
      <span className="password-input-wrap">
        <input
          id={id}
          type={visible ? "text" : "password"}
          value={value}
          autoComplete={autoComplete}
          onChange={(event) => onChange(event.target.value)}
          required
        />
        <button
          type="button"
          className="password-visibility"
          onClick={() => setVisible((current) => !current)}
          aria-label={`${label} ${visible ? "숨기기" : "표시"}`}
          aria-pressed={visible}
        >
          {visible ? "숨기기" : "보기"}
        </button>
      </span>
    </label>
  );
}

export function ChangePasswordDialog({ open, onClose, required = false }: ChangePasswordDialogProps) {
  const { clearSession } = useAuth();
  const formId = useId();
  const [currentPassword, setCurrentPassword] = useState("");
  const [newPassword, setNewPassword] = useState("");
  const [confirmation, setConfirmation] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    if (!open) {
      return undefined;
    }
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape" && !busy && !required) {
        onClose();
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [open, busy, required, onClose]);

  useEffect(() => {
    if (!open) {
      setCurrentPassword("");
      setNewPassword("");
      setConfirmation("");
      setError(null);
      setBusy(false);
    }
  }, [open]);

  if (!open) {
    return null;
  }

  async function handleSubmit(event: FormEvent) {
    event.preventDefault();
    const validation = validatePasswordChange({ currentPassword, newPassword, confirmation });
    if (validation) {
      setError(validation);
      return;
    }
    setBusy(true);
    setError(null);
    try {
      await changeMyPassword(currentPassword, newPassword);
      // 서버가 이 시점에 모든 Refresh Token과 Access Token 세대를 폐기했다.
      markExplicitLogout();
      markPasswordChanged();
      onClose();
      clearSession();
      navigate("/login");
    } catch (cause) {
      setError(describePasswordChangeError(cause));
      if (cause instanceof ApiError && cause.status === 401) {
        clearSession();
      }
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="dialog-backdrop" role="presentation" onMouseDown={(event) => {
      if (event.target === event.currentTarget && !busy && !required) onClose();
    }}>
      <section className="password-dialog panel-card" role="dialog" aria-modal="true" aria-labelledby={`${formId}-title`}>
        <div className="section-head">
          <div>
            <p className="eyebrow">계정 보안</p>
            <h2 id={`${formId}-title`}>비밀번호 변경</h2>
          </div>
          {!required ? <button type="button" className="ghost-button" onClick={onClose} disabled={busy} aria-label="닫기">닫기</button> : null}
        </div>
        <p className="page-lede password-policy-hint">
          {PASSWORD_MIN_LENGTH}–{PASSWORD_MAX_LENGTH}자로 입력하세요. 최근 5개 또는 최근 3개월 이내 사용한 비밀번호는 재사용할 수 없습니다.
        </p>
        <form className="password-change-form" onSubmit={handleSubmit}>
          <PasswordField id={`${formId}-current`} label="현재 비밀번호" value={currentPassword}
            autoComplete="current-password" onChange={setCurrentPassword} />
          <PasswordField id={`${formId}-new`} label="새 비밀번호" value={newPassword}
            autoComplete="new-password" onChange={setNewPassword} />
          <PasswordField id={`${formId}-confirmation`} label="새 비밀번호 확인" value={confirmation}
            autoComplete="new-password" onChange={setConfirmation} />
          {error ? <div className="banner error" role="alert">{error}</div> : null}
          {required ? <div className="banner info" role="status">임시 비밀번호를 변경해야 다른 기능을 사용할 수 있습니다.</div> : null}
          <div className="dialog-actions">
            {!required ? <button type="button" className="ghost-button" onClick={onClose} disabled={busy}>취소</button> : null}
            <button type="submit" className="primary-button" disabled={busy}>
              {busy ? "변경 중…" : "비밀번호 변경"}
            </button>
          </div>
        </form>
      </section>
    </div>
  );
}
