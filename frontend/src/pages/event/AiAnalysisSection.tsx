import { useEffect, useState } from "react";
import { fetchEventDetail, requestAnalysis } from "../../api";
import type { AiStructuredAnalysis, DetectionEventDetail } from "../../types";
import { formatFullDate } from "../../lib/format";
import { formatConfidence, formatEscalation, resolveAiReportView } from "../../lib/aiReport";
import type { AiReportView } from "../../lib/aiReport";
import { useAuth } from "../../contexts/AuthContext";
import { DataState } from "../../components/DataState";
import { useFeatureFlags } from "../../hooks/useFeatureFlags";
import { resolveActionError } from "./eventShared";

/* ── AI 보조 분석 ─────────────────────────────── */

export function AiAnalysisSection({
  event,
  onReportChange
}: {
  event: DetectionEventDetail;
  onReportChange: (updater: (current: DetectionEventDetail | null) => DetectionEventDetail | null) => void;
}) {
  const [analyzing, setAnalyzing] = useState(false);
  const [analysisError, setAnalysisError] = useState<string | null>(null);
  // 요청 중에는 패널 전체를 진행 중 상태로 전환해 응답 도착 즉시 리포트가 그 자리에 표시된다.
  const view: AiReportView = analyzing ? { kind: "pending" } : resolveAiReportView(event.aiReport);
  const authed = useAuth().canOperate;
  // AI 분석 서버가 연결되지 않은 배포에서는 누를 수 없는 요청 버튼 대신 상태를 알려준다.
  const aiOff = useFeatureFlags().aiEnabled === false;
  const reportStatus = event.aiReport?.status;

  // 백로그 워커 등이 걸어둔 PENDING/IN_PROGRESS 리포트는 완료 시점에 자동 반영한다(수동 새로고침 불필요).
  useEffect(() => {
    if (analyzing || (reportStatus !== "PENDING" && reportStatus !== "IN_PROGRESS")) {
      return;
    }
    let active = true;
    const timer = setInterval(async () => {
      try {
        const detail = await fetchEventDetail(event.id);
        const next = detail.aiReport;
        if (!active || !next || next.status === "PENDING" || next.status === "IN_PROGRESS") {
          return;
        }
        onReportChange((current) => (current ? { ...current, aiReport: next } : current));
      } catch {
        // 일시적 조회 실패는 다음 주기에 재시도
      }
    }, 3000);
    return () => {
      active = false;
      clearInterval(timer);
    };
  }, [event.id, reportStatus, analyzing, onReportChange]);

  const handleAnalyze = async () => {
    setAnalyzing(true);
    setAnalysisError(null);
    try {
      const report = await requestAnalysis(event.id);
      onReportChange((current) => (current ? { ...current, aiReport: report } : current));
    } catch (cause) {
      setAnalysisError(
        resolveActionError(cause, "AI 분석 요청에 실패했습니다. 분석 서버 상태를 확인해주세요.")
      );
    } finally {
      setAnalyzing(false);
    }
  };

  return (
    <article className="panel-card wide-span">
      <div className="section-head compact">
        <div>
          <p className="section-kicker">AI 보조 분석</p>
          <h2>근거 기반 분석 리포트</h2>
        </div>
        {authed && !aiOff && view.kind !== "failed" ? (
          <button type="button" className="ghost-button" onClick={handleAnalyze} disabled={analyzing}>
            {analyzing ? "분석 요청 중..." : view.kind === "none" ? "AI 분석 요청" : "재분석 요청"}
          </button>
        ) : null}
      </div>

      <p className="assist-note">
        AI 리포트는 룰 탐지 결과를 설명하는 <strong>보조 근거</strong>이며 운영 판단을 대체하지
        않습니다. 최종 판정과 상태 변경은 담당 분석가의 책임입니다.
      </p>

      {analysisError ? <div className="banner error">{analysisError}</div> : null}

      {event.aiReport && !analyzing ? (
        <div className="report-meta">
          <span className={`status-pill analysis-${event.aiReport.status.toLowerCase()}`}>
            {ANALYSIS_STATUS_LABELS[event.aiReport.status] ?? event.aiReport.status}
          </span>
          {event.aiReport.provider ? (
            <span>
              {event.aiReport.provider}
              {event.aiReport.model ? ` · ${event.aiReport.model}` : ""}
            </span>
          ) : null}
          {event.aiReport.analyzedAt ? <span>{formatFullDate(event.aiReport.analyzedAt)}</span> : null}
        </div>
      ) : null}

      {view.kind === "none" ? (
        <DataState
          empty
          emptyMessage={
            aiOff
              ? "이 환경에는 AI 분석 서버가 연결되어 있지 않습니다. 탐지와 처리는 규칙 근거만으로 진행합니다."
              : authed
              ? "아직 분석 리포트가 없습니다. 상단 버튼으로 분석을 요청하세요."
              : "아직 분석 리포트가 없습니다. 분석 요청은 분석가·관리자만 할 수 있습니다."
          }
        />
      ) : null}

      {view.kind === "pending" ? (
        <DataState loading loadingMessage="AI 분석이 진행 중입니다. 완료되면 결과가 자동으로 표시됩니다." />
      ) : null}

      {view.kind === "failed" ? (
        <div className="data-state error" role="alert">
          <p>AI 분석에 실패했습니다. 분석 서버 또는 프로바이더 상태를 확인한 뒤 재시도할 수 있습니다.</p>
          {authed && !aiOff ? (
            <button type="button" className="ghost-button" onClick={handleAnalyze} disabled={analyzing}>
              {analyzing ? "재시도 중..." : "분석 재시도"}
            </button>
          ) : null}
        </div>
      ) : null}

      {view.kind === "empty" ? (
        <DataState empty emptyMessage="리포트 본문이 아직 생성되지 않았습니다." />
      ) : null}

      {view.kind === "text" ? (
        <>
          {view.degraded ? (
            <div className="banner warn">
              구조화 분석을 생성하지 못해 텍스트 리포트만 표시합니다 (degraded).
            </div>
          ) : null}
          <pre className="report-body">{view.report}</pre>
        </>
      ) : null}

      {view.kind === "structured" ? <StructuredReport analysis={view.analysis} rawReport={view.report} /> : null}
    </article>
  );
}

const ANALYSIS_STATUS_LABELS: Record<string, string> = {
  PENDING: "분석 대기",
  IN_PROGRESS: "분석 중",
  COMPLETED: "분석 완료",
  FAILED: "분석 실패"
};

function StructuredReport({
  analysis,
  rawReport
}: {
  analysis: AiStructuredAnalysis;
  rawReport: string | null;
}) {
  const [showRaw, setShowRaw] = useState(false);
  const confidence = formatConfidence(analysis.confidence);
  const escalation = formatEscalation(analysis.escalationLevel);

  return (
    <div className="ai-structured">
      <div className="ai-badges">
        {confidence ? (
          <span className={`status-pill confidence-${analysis.confidence}`}>{confidence}</span>
        ) : null}
        {escalation ? (
          <span className={`status-pill escalation-${analysis.escalationLevel}`}>{escalation}</span>
        ) : null}
      </div>

      {analysis.riskSummary ? <p className="ai-risk-summary">{analysis.riskSummary}</p> : null}

      <div className="ai-columns">
        <div className="ai-block">
          <h3>근거 데이터</h3>
          {analysis.evidence.length > 0 ? (
            <ul className="ai-evidence-list">
              {analysis.evidence.map((item, index) => (
                <li key={`${item.source}-${index}`}>
                  <span className="evidence-source mono">{item.source}</span>
                  <span>{item.fact}</span>
                </li>
              ))}
            </ul>
          ) : (
            <p className="ai-empty-note">
              근거 데이터 없음 — 모델이 근거 없이 판단했을 수 있으므로 주의하세요.
            </p>
          )}
        </div>

        <div className="ai-block">
          <h3>가능 시나리오</h3>
          {analysis.possibleScenarios.length > 0 ? (
            <ul className="ai-plain-list">
              {analysis.possibleScenarios.map((item, index) => (
                <li key={index}>{item}</li>
              ))}
            </ul>
          ) : (
            <p className="ai-empty-note">제시된 시나리오가 없습니다.</p>
          )}
        </div>

        <div className="ai-block">
          <h3>권장 조치 (우선순위 순)</h3>
          {analysis.recommendedActions.length > 0 ? (
            <ol className="ai-plain-list">
              {analysis.recommendedActions.map((item, index) => (
                <li key={index}>{item}</li>
              ))}
            </ol>
          ) : (
            <p className="ai-empty-note">권장 조치가 없습니다.</p>
          )}
        </div>

        <div className="ai-block">
          <h3>오탐 가능 요인</h3>
          {analysis.falsePositiveFactors.length > 0 ? (
            <ul className="ai-plain-list">
              {analysis.falsePositiveFactors.map((item, index) => (
                <li key={index}>{item}</li>
              ))}
            </ul>
          ) : (
            <p className="ai-empty-note">식별된 오탐 요인이 없습니다.</p>
          )}
        </div>
      </div>

      {rawReport ? (
        <div className="ai-raw">
          <button type="button" className="ghost-button" onClick={() => setShowRaw((value) => !value)}>
            {showRaw ? "원문 리포트 접기" : "원문 리포트 보기"}
          </button>
          {showRaw ? <pre className="report-body">{rawReport}</pre> : null}
        </div>
      ) : null}
    </div>
  );
}
