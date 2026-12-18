import { startTransition, useEffect, useState } from "react";
import { fetchDetectionRules } from "../../api";
import type { DetectionRules } from "../../types";
import { useAuth } from "../../contexts/AuthContext";
import { RISK_LEVEL_LABELS } from "../../lib/format";
import { PolicySuggestionsPanel } from "../../components/PolicySuggestionsPanel";
import { ThresholdEditor } from "./ThresholdEditor";

export function AdminPolicies() {
  const isAdmin = useAuth().isAdmin;
  const [rules, setRules] = useState<DetectionRules | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let active = true;

    fetchDetectionRules()
      .then((rulesData) => {
        if (active) {
          startTransition(() => {
            setRules(rulesData);
            setError(null);
            setLoading(false);
          });
        }
      })
      .catch(() => {
        if (active) {
          startTransition(() => {
            setError("정책 정보 조회에 실패했습니다.");
            setLoading(false);
          });
        }
      });

    return () => {
      active = false;
    };
  }, []);

  return (
    <>
      <p className="hint-text">
        {isAdmin
          ? "탐지 임계값과 주소 목록(관심 주소·자사 입출금 지갑)을 아래에서 수정하고, 분석가가 제안한 예외 주소를 검토합니다. 변경은 즉시 탐지에 반영되고 감사 로그에 기록됩니다."
          : "현재 적용 중인 탐지 기준과 예외 주소 제안 현황입니다. 기준 변경과 제안 승인은 관리자가 합니다."}
      </p>

      {error ? <div className="banner error">{error}</div> : null}
      {loading ? <div className="empty-state">불러오는 중...</div> : null}

      {rules ? (
        <section className="glass-card">
          <div className="section-head compact">
            <div>
              <p className="section-kicker">탐지 정책</p>
              <h2>적용 중인 탐지 규칙</h2>
            </div>
            <span className="status-pill elevated">mode: {rules.mode}</span>
          </div>
          <div className="table-wrap">
            {rules.rules.map((rule) => (
              <div className="policy-row" key={rule.eventType}>
                <div>
                  <strong>{rule.name}</strong>
                  <small className="mono">{rule.eventType}</small>
                </div>
                <span>{rule.threshold}</span>
                <span>
                  {RISK_LEVEL_LABELS[rule.baseRiskLevel] ?? rule.baseRiskLevel} · {rule.baseRiskScore}점
                </span>
                <span className={`status-pill ${rule.active ? "elevated" : "lifecycle-resolved"}`}>
                  {rule.active ? "활성" : "조건 미설정"}
                </span>
              </div>
            ))}
          </div>
        </section>
      ) : null}

      <PolicySuggestionsPanel />

      {rules && isAdmin ? <ThresholdEditor rules={rules} onSaved={setRules} /> : null}
    </>
  );
}
