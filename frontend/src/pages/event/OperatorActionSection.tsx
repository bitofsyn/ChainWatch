import { useState } from "react";
import type { FormEvent } from "react";
import { updateEventStatus } from "../../api";
import type { DetectionEventDetail, EventLifecycleStatus } from "../../types";
import { formatFullDate, formatLifecycleStatus, LIFECYCLE_STATUS_ORDER } from "../../lib/format";
import { buildStatusPatchBody, requiredReasonField, validateStatusChange } from "../../lib/workflow";
import { useAuth } from "../../contexts/AuthContext";
import { StatusBadge } from "../../components/StatusBadge";
import { DataState } from "../../components/DataState";
import { resolveActionError } from "./eventShared";

/* ── 운영 액션 (상태 변경 workflow) ─────────────── */

export function OperatorActionSection({
  event,
  onEventChange
}: {
  event: DetectionEventDetail;
  onEventChange: (updater: (current: DetectionEventDetail | null) => DetectionEventDetail | null) => void;
}) {
  const [targetStatus, setTargetStatus] = useState<EventLifecycleStatus>(event.status);
  const [assignee, setAssignee] = useState(event.assignee ?? "");
  const [resolutionReason, setResolutionReason] = useState(event.resolutionReason ?? "");
  const [falsePositiveReason, setFalsePositiveReason] = useState(event.falsePositiveReason ?? "");
  const [notes, setNotes] = useState(event.notes ?? "");
  const [saving, setSaving] = useState(false);
  const [formError, setFormError] = useState<string | null>(null);
  const [success, setSuccess] = useState<string | null>(null);

  const { user: currentUser, canOperate: authed } = useAuth();
  const reasonField = requiredReasonField(targetStatus);

  const handleSubmit = async (formEvent: FormEvent) => {
    formEvent.preventDefault();
    setSuccess(null);

    const draft = {
      status: targetStatus,
      assignee,
      resolutionReason,
      falsePositiveReason,
      notes
    };
    const validationError = validateStatusChange(draft);
    if (validationError) {
      setFormError(validationError);
      return;
    }

    setSaving(true);
    setFormError(null);
    try {
      const updated = await updateEventStatus(event.id, buildStatusPatchBody(draft));
      onEventChange((current) =>
        current
          ? {
              ...current,
              status: updated.status,
              assignee: updated.assignee ?? null,
              statusChangedAt: updated.statusChangedAt ?? null,
              resolutionReason: updated.resolutionReason ?? null,
              falsePositiveReason: updated.falsePositiveReason ?? null,
              notes: updated.notes ?? null
            }
          : current
      );
      setSuccess(`이벤트 #${event.id} 상태를 '${formatLifecycleStatus(updated.status)}'(으)로 변경했습니다.`);
    } catch (cause) {
      setFormError(resolveActionError(cause, "상태 변경에 실패했습니다. 다시 시도해주세요."));
    } finally {
      setSaving(false);
    }
  };

  if (!authed) {
    return (
      <article className="panel-card wide-span">
        <div className="section-head compact">
          <div>
            <p className="section-kicker">운영 액션</p>
            <h2>처리 상태 관리</h2>
          </div>
        </div>
        <DataState
          unauthorized
          unauthorizedMessage={`현재 상태: ${formatLifecycleStatus(event.status)}. 상태 변경과 담당자 지정은 분석가·관리자만 할 수 있습니다.`}
        />
      </article>
    );
  }

  return (
    <article className="panel-card wide-span">
      <div className="section-head compact">
        <div>
          <p className="section-kicker">운영 액션</p>
          <h2>처리 상태 관리</h2>
        </div>
        <div className="current-status">
          현재 <StatusBadge status={event.status} />
          {event.statusChangedAt ? <small>{formatFullDate(event.statusChangedAt)}</small> : null}
        </div>
      </div>

      {event.resolutionReason ? (
        <p className="reason-note">해결 사유: {event.resolutionReason}</p>
      ) : null}
      {event.falsePositiveReason ? (
        <p className="reason-note">오탐 사유: {event.falsePositiveReason}</p>
      ) : null}

      <form className="workflow-form" onSubmit={handleSubmit}>
        <fieldset className="status-actions" disabled={saving}>
          <legend>변경할 상태</legend>
          {LIFECYCLE_STATUS_ORDER.map((status) => (
            <button
              key={status}
              type="button"
              className={`status-choice ${targetStatus === status ? "selected" : ""} ${
                status === "FALSE_POSITIVE" ? "danger-ish" : ""
              }`}
              aria-pressed={targetStatus === status}
              onClick={() => {
                setTargetStatus(status);
                setFormError(null);
                setSuccess(null);
              }}
            >
              {formatLifecycleStatus(status)}
            </button>
          ))}
        </fieldset>

        {reasonField === "resolutionReason" ? (
          <label className="workflow-field">
            해결 사유 <em className="required-mark">(필수, 500자 이내)</em>
            <textarea
              value={resolutionReason}
              maxLength={500}
              rows={2}
              placeholder="예: 자사 지갑 간 내부 이동으로 확인되어 정상 처리"
              onChange={(evt) => setResolutionReason(evt.target.value)}
            />
          </label>
        ) : null}

        {reasonField === "falsePositiveReason" ? (
          <label className="workflow-field">
            오탐 사유 <em className="required-mark">(필수, 500자 이내)</em>
            <textarea
              value={falsePositiveReason}
              maxLength={500}
              rows={2}
              placeholder="예: 화이트리스트 지갑 간 정기 리밸런싱으로 확인"
              onChange={(evt) => setFalsePositiveReason(evt.target.value)}
            />
          </label>
        ) : null}

        <div className="workflow-row">
          <label className="workflow-field">
            <span className="workflow-field-head">
              담당자 <em>(비우면 담당자 해제)</em>
              {currentUser && assignee.toLowerCase() !== currentUser.username.toLowerCase() ? (
                <button
                  type="button"
                  className="inline-link-button"
                  onClick={() => setAssignee(currentUser.username)}
                >
                  나에게 할당
                </button>
              ) : null}
            </span>
            <input
              type="text"
              value={assignee}
              maxLength={100}
              placeholder="예: alice"
              onChange={(evt) => setAssignee(evt.target.value)}
            />
          </label>
          <label className="workflow-field notes-field">
            운영 메모 <em>(2000자 이내)</em>
            <textarea
              value={notes}
              maxLength={2000}
              rows={2}
              placeholder="조사 내용, 참고 링크 등"
              onChange={(evt) => setNotes(evt.target.value)}
            />
          </label>
        </div>

        {formError ? <div className="banner error">{formError}</div> : null}
        {success ? <div className="banner success">{success}</div> : null}

        <div className="workflow-submit">
          <button type="submit" className="primary-button" disabled={saving}>
            {saving ? "저장 중..." : "상태 변경 저장"}
          </button>
        </div>
      </form>
    </article>
  );
}
