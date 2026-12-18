import { startTransition, useCallback, useEffect, useState } from "react";
import {
  fetchCollectorState,
  fetchDetectionRules,
  fetchHealth,
  fetchOperationalSettings,
  fetchPipelineStatus,
  fetchPolicySuggestions,
  fetchUsers
} from "../../api";
import type {
  DetectionRules,
  HealthResponse,
  PipelineStatus,
  OperationalSettings,
  PolicySuggestion,
  UserAccountItem
} from "../../types";
import { formatNumber } from "../../lib/opsOverview";

interface HubData {
  health: HealthResponse;
  lastCollectedBlock: number | null;
  settings: OperationalSettings;
  rules: DetectionRules;
  suggestions: PolicySuggestion[];
  users: UserAccountItem[];
  pipeline: PipelineStatus;
}

/**
 * 관리자 첫 화면. 관리자가 바꿀 수 있는 것(수집, 탐지 기준, 알림, 예외 주소, 사용자)의 현재 상태를
 * 한눈에 보여주고 각 설정 화면으로 보낸다.
 */
export function AdminDashboard() {
  const [data, setData] = useState<HubData | null>(null);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async () => {
    try {
      const [health, state, settings, rules, suggestions, users, pipeline] = await Promise.all([
        fetchHealth(),
        fetchCollectorState(),
        fetchOperationalSettings(),
        fetchDetectionRules(),
        fetchPolicySuggestions(),
        fetchUsers(),
        fetchPipelineStatus()
      ]);
      startTransition(() => {
        setData({
          health,
          lastCollectedBlock: state.lastCollectedBlock,
          settings,
          rules,
          suggestions,
          users,
          pipeline
        });
        setError(null);
      });
    } catch {
      startTransition(() => setError("설정 현황을 불러오지 못했습니다. 백엔드 상태를 확인해주세요."));
    }
  }, []);

  useEffect(() => {
    load();
  }, [load]);

  if (!data) {
    return error ? <div className="banner error">{error}</div> : <div className="empty-state">불러오는 중...</div>;
  }

  const { settings, rules, suggestions, users, pipeline } = data;
  const activeRules = rules.rules.filter((rule) => rule.active).length;
  const pendingSuggestions = suggestions.filter((item) => item.status === "PENDING").length;
  const activeExclusions = suggestions.filter((item) => item.status === "ACCEPTED").length;
  const activeUsers = users.filter((user) => user.active);
  const countRole = (role: string) => activeUsers.filter((user) => user.role === role).length;
  const downComponents = pipeline.components.filter((component) => component.status === "DOWN");
  const channels = [settings.slackConfigured ? "Slack" : null, settings.discordConfigured ? "Discord" : null]
    .filter(Boolean)
    .join(" · ");
  const hasBlock = data.lastCollectedBlock != null && data.lastCollectedBlock >= 0;

  return (
    <>
      {error ? <div className="banner error">{error}</div> : null}
      <p className="hint-text">
        관리자가 바꿀 수 있는 설정의 현재 상태입니다. 변경은 재시작 없이 바로 적용되고 감사 로그에 기록됩니다.
      </p>

      <section className="settings-hub">
        <SettingCard
          title="블록 수집"
          state={settings.collectorEnabled ? "자동 수집 켜짐" : "자동 수집 꺼짐"}
          on={settings.collectorEnabled}
          detail={
            hasBlock
              ? `마지막 수집 블록 #${formatNumber(data.lastCollectedBlock as number)}`
              : "아직 수집한 블록이 없습니다. 수동 수집으로 데이터를 채울 수 있습니다."
          }
          href="#/admin/collection"
          action="수집 설정·수동 수집"
        />
        <SettingCard
          title="탐지 기준"
          state={`규칙 ${activeRules}/${rules.rules.length}개 활성`}
          on={activeRules > 0}
          detail={`대규모 이체 ${rules.thresholds.largeTransferThresholdEth} ETH 이상 · 반복 이체 ${rules.thresholds.rapidTransferWindowMinutes}분 내 ${rules.thresholds.rapidTransferThresholdCount}회 · 자금 분산 ${rules.thresholds.fanOutThresholdRecipients}개 주소`}
          href="#/admin/policies"
          action="임계값·주소 목록 수정"
        />
        <SettingCard
          title="알림"
          state={settings.notificationEnabled ? "웹훅 알림 켜짐" : "웹훅 알림 꺼짐"}
          on={settings.notificationEnabled}
          detail={`위험 점수 ${settings.minRiskScore}점 이상 알림 · ${channels || "연결된 채널 없음"}`}
          href="#/admin/collection"
          action="알림 채널 설정"
        />
        <SettingCard
          title="탐지 예외 주소"
          state={pendingSuggestions > 0 ? `검토 대기 ${pendingSuggestions}건` : "검토할 제안 없음"}
          on={pendingSuggestions > 0}
          attention={pendingSuggestions > 0}
          detail={`분석가가 제안한 오탐 주소입니다. 현재 예외 적용 중 ${activeExclusions}건.`}
          href="#/admin/policies"
          action="제안 검토"
        />
        <SettingCard
          title="사용자"
          state={`활성 계정 ${activeUsers.length}개`}
          on
          detail={`관리자 ${countRole("ADMIN")} · 분석가 ${countRole("ANALYST")} · 조회자 ${countRole("VIEWER")}`}
          href="#/admin/users"
          action="계정·비밀번호 관리"
        />
        <SettingCard
          title="시스템 상태"
          state={downComponents.length > 0 ? `장애 ${downComponents.length}건` : "정상 동작 중"}
          on={downComponents.length === 0}
          attention={downComponents.length > 0}
          detail={`백엔드 ${data.health.status} · 변경 이력은 감사 로그에서 확인합니다.`}
          href="#/admin/pipeline"
          action="파이프라인 상태"
          secondaryHref="#/admin/audit"
          secondaryAction="감사 로그"
        />
      </section>
    </>
  );
}

interface SettingCardProps {
  title: string;
  state: string;
  /** 켜짐/정상 상태면 강조색으로 표시 */
  on: boolean;
  /** 관리자의 조치가 필요한 상태 */
  attention?: boolean;
  detail: string;
  href: string;
  action: string;
  secondaryHref?: string;
  secondaryAction?: string;
}

function SettingCard({
  title,
  state,
  on,
  attention,
  detail,
  href,
  action,
  secondaryHref,
  secondaryAction
}: SettingCardProps) {
  return (
    <article className={`glass-card setting-card ${attention ? "needs-attention" : ""}`}>
      <p className="section-kicker">{title}</p>
      <strong className={`setting-state ${on ? "is-on" : "is-off"}`}>{state}</strong>
      <p className="setting-detail">{detail}</p>
      <div className="setting-actions">
        <a className="ghost-button" href={href}>
          {action}
        </a>
        {secondaryHref && secondaryAction ? (
          <a className="ghost-button" href={secondaryHref}>
            {secondaryAction}
          </a>
        ) : null}
      </div>
    </article>
  );
}
