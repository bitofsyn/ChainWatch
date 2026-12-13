import { useEffect, useState } from "react";
import { ApiError, approvePasswordResetRequest, fetchPasswordResetRequests, rejectPasswordResetRequest } from "../../api";
import type { PasswordResetRequestItem } from "../../types";
import { formatFullDate } from "../../lib/format";

export function PasswordResetRequestsPanel() {
  const [items, setItems] = useState<PasswordResetRequestItem[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [issued, setIssued] = useState<{ username: string; password: string } | null>(null);
  const [busy, setBusy] = useState<number | null>(null);
  async function load() { try { setItems(await fetchPasswordResetRequests()); } catch { setError("초기화 요청을 불러오지 못했습니다."); } }
  useEffect(() => { void load(); }, []);
  async function approve(item: PasswordResetRequestItem) {
    if (!window.confirm(`${item.username}의 본인 확인을 완료했고 임시 비밀번호를 발급할까요?`)) return;
    setBusy(item.id); setError(null); setIssued(null);
    try { const result = await approvePasswordResetRequest(item.id); setIssued({ username: item.username, password: result.temporaryPassword }); await load(); }
    catch (cause) {
      if (cause instanceof ApiError && (cause.status === 404 || cause.status === 409)) {
        setError("이미 처리되었거나 만료된 요청입니다. 목록을 새로고침했습니다.");
        await load();
      } else {
        setError("요청을 승인하지 못했습니다. 잠시 후 다시 시도하고 계속되면 서버 로그를 확인하세요.");
      }
    } finally { setBusy(null); }
  }
  async function reject(item: PasswordResetRequestItem) {
    const note = window.prompt("거절 메모(선택)") ?? undefined;
    if (note === undefined) return; setBusy(item.id); setError(null);
    try { await rejectPasswordResetRequest(item.id, note); await load(); }
    catch { setError("요청 거절에 실패했습니다."); } finally { setBusy(null); }
  }
  const pending = items.filter((item) => item.status === "PENDING");
  return <section className="glass-card" style={{ marginBottom: 18 }}>
    <div className="section-head compact"><div><p className="section-kicker">계정 복구</p><h2>비밀번호 초기화 요청</h2></div></div>
    <p className="hint-text">등록된 외부 채널로 본인을 확인한 뒤 승인하세요. 계정 존재 여부는 요청자에게 공개되지 않습니다.</p>
    {error ? <div className="banner error" role="alert">{error}</div> : null}
    {issued ? <div className="banner success" role="status"><strong>{issued.username}</strong> 임시 비밀번호: <span className="mono">{issued.password}</span> — 이 화면에서 한 번만 표시됩니다. 안전한 채널로 전달하세요.</div> : null}
    {pending.length === 0 ? <p className="empty-state">대기 중인 요청이 없습니다.</p> : <div className="table-scroll"><table className="data-table"><thead><tr><th>사용자</th><th>요청 시각</th><th>만료 시각</th><th>작업</th></tr></thead><tbody>
      {pending.map((item) => <tr key={item.id}><td><strong>{item.username}</strong><br/><span className="muted">{item.displayName}</span></td><td>{formatFullDate(item.createdAt)}</td><td>{formatFullDate(item.expiresAt)}</td><td><div className="table-actions"><button className="primary-button" disabled={busy === item.id} onClick={() => void approve(item)}>본인 확인 후 승인</button><button className="ghost-button" disabled={busy === item.id} onClick={() => void reject(item)}>거절</button></div></td></tr>)}
    </tbody></table></div>}
  </section>;
}
