import { EventCaseworkSection } from "../components/EventCaseworkSection";
import { startTransition, useEffect, useState } from "react";
import { ApiError, fetchEventDetail, fetchTransaction } from "../api";
import type { DetectionEventDetail, TransactionItem } from "../types";
import { formatAmount, formatDate, formatEventType, formatFullDate, shortenAddress } from "../lib/format";
import { resolveRuleEvidence } from "../lib/ruleEvidence";
import { describeRedetection } from "../lib/events";
import { ConfirmationBadge } from "../components/ConfirmationBadge";
import { RiskBadge } from "../components/RiskBadge";
import { StatusBadge } from "../components/StatusBadge";
import { ChainBadge } from "../components/ChainBadge";
import { DataState } from "../components/DataState";
import { AiAnalysisSection } from "./event/AiAnalysisSection";
import { OperatorActionSection } from "./event/OperatorActionSection";

interface EventDetailPageProps {
  eventId: number;
}

export function EventDetailPage({ eventId }: EventDetailPageProps) {
  const [event, setEvent] = useState<DetectionEventDetail | null>(null);
  const [transaction, setTransaction] = useState<TransactionItem | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [reloadKey, setReloadKey] = useState(0);

  useEffect(() => {
    let active = true;

    async function load() {
      setLoading(true);
      setEvent(null);
      setTransaction(null);
      try {
        const detail = await fetchEventDetail(eventId);
        let tx: TransactionItem | null = null;
        if (detail.transactionId != null) {
          try {
            tx = await fetchTransaction(detail.transactionId);
          } catch {
            tx = null;
          }
        }

        if (!active) {
          return;
        }
        startTransition(() => {
          setEvent(detail);
          setTransaction(tx);
          setError(null);
          setLoading(false);
        });
      } catch (cause) {
        if (!active) {
          return;
        }
        const notFound = cause instanceof ApiError && cause.status === 404;
        startTransition(() => {
          setError(
            notFound
              ? `이벤트 #${eventId}를 찾을 수 없습니다.`
              : "이벤트 상세 조회에 실패했습니다. 백엔드 상태를 확인해주세요."
          );
          setLoading(false);
        });
      }
    }

    load();
    return () => {
      active = false;
    };
  }, [eventId, reloadKey]);

  return (
    <>
      <section className="page-head">
        <div>
          <a className="back-link" href="#/events">
            ← 이상거래 큐
          </a>
          <p className="eyebrow">이상거래 상세 · 이벤트 #{eventId}</p>
          <h1>{event ? formatEventType(event.eventType) : `이벤트 #${eventId}`}</h1>
        </div>
      </section>

      <DataState
        loading={loading}
        error={error}
        onRetry={() => setReloadKey((key) => key + 1)}
        loadingMessage="이벤트 상세를 불러오는 중..."
      />

      {event ? (
        <>
          <SummaryStrip event={event} />

          <section className="detail-grid">
            <RuleEvidenceSection event={event} />
            <TransactionEvidenceSection event={event} transaction={transaction} />
            <AiAnalysisSection event={event} onReportChange={setEvent} />
            <OperatorActionSection event={event} onEventChange={setEvent} />
            <EventCaseworkSection event={event} />
          </section>
        </>
      ) : null}
    </>
  );
}

/* ── 상단 요약 스트립 ─────────────────────────── */

function SummaryStrip({ event }: { event: DetectionEventDetail }) {
  return (
    <section className="summary-strip" aria-label="이벤트 요약">
      <div className="summary-cell">
        <span>위험</span>
        <div className="summary-value">
          <strong className="summary-score">{event.riskScore}</strong>
          <RiskBadge riskLevel={event.riskLevel} riskScore={event.riskScore} />
        </div>
      </div>
      <div className="summary-cell">
        <span>상태</span>
        <div className="summary-value">
          <StatusBadge status={event.status} />
        </div>
        {event.statusChangedAt ? <small>{formatDate(event.statusChangedAt)} 변경</small> : null}
      </div>
      <div className="summary-cell">
        <span>유형</span>
        <div className="summary-value">{formatEventType(event.eventType)}</div>
      </div>
      <div className="summary-cell">
        <span>체인</span>
        <div className="summary-value">
          <ChainBadge network={event.network} />
        </div>
      </div>
      <div className="summary-cell">
        <span>담당자</span>
        <div className="summary-value">
          {event.assignee || <span className="cell-muted">미지정</span>}
        </div>
      </div>
      <div className="summary-cell">
        <span>지갑</span>
        <div className="summary-value mono">
          <a href={`#/wallets/${encodeURIComponent(event.walletAddress)}`} title={event.walletAddress}>
            {shortenAddress(event.walletAddress)}
          </a>
        </div>
      </div>
      <div className="summary-cell">
        <span>트랜잭션</span>
        <div className="summary-value mono">
          {event.txHash ? (
            event.transactionId != null ? (
              <a href={`#/transactions/${event.transactionId}`} title={event.txHash}>
                {shortenAddress(event.txHash)}
              </a>
            ) : (
              <span title={event.txHash}>{shortenAddress(event.txHash)}</span>
            )
          ) : (
            "-"
          )}
        </div>
      </div>
      <div className="summary-cell">
        <span>탐지 시각</span>
        <div className="summary-value">{formatDate(event.detectedAt)}</div>
        {describeRedetection(event) ? (
          <small title="같은 지갑·규칙이 다시 탐지하면 새 이벤트를 만들지 않고 이 이벤트에 합칩니다.">
            {describeRedetection(event)}
          </small>
        ) : null}
      </div>
    </section>
  );
}

/* ── 룰 근거 ─────────────────────────────────── */

function RuleEvidenceSection({ event }: { event: DetectionEventDetail }) {
  const evidenceEntries = resolveRuleEvidence(event.evidence);

  return (
    <article className="panel-card">
      <div className="section-head compact">
        <div>
          <p className="section-kicker">룰 근거</p>
          <h2>탐지 규칙 판정</h2>
        </div>
        <a className="ghost-button" href="#/rules">
          규칙 기준 보기
        </a>
      </div>

      <div className="risk-score-panel">
        <strong>{event.riskScore}</strong>
        <span>위험 점수 (0-100)</span>
        <div className="bar-track">
          <div className="bar-fill" style={{ width: `${event.riskScore}%` }} />
        </div>
      </div>

      <dl className="detail-list">
        <div>
          <dt>탐지 규칙</dt>
          <dd>
            {formatEventType(event.eventType)}
            {event.ruleVersion ? (
              <span className="rule-version mono"> v{event.ruleVersion}</span>
            ) : null}
          </dd>
        </div>
        <div>
          <dt>탐지 근거</dt>
          <dd>{event.summary}</dd>
        </div>
        <div>
          <dt>탐지 시각</dt>
          <dd>{formatFullDate(event.detectedAt)}</dd>
        </div>
        {event.redetectionCount ? (
          <div>
            <dt>재탐지</dt>
            <dd>
              이 이벤트가 열려 있는 동안 같은 지갑·규칙이 {event.redetectionCount.toLocaleString("ko-KR")}회 더
              탐지했습니다. 마지막 탐지 {formatFullDate(event.lastDetectedAt ?? event.detectedAt)}. 거래별 기록은 처리
              이력에 있습니다.
            </dd>
          </div>
        ) : null}
      </dl>

      {evidenceEntries ? (
        <>
          <div className="section-head compact related-head">
            <div>
              <p className="section-kicker">발화 근거 데이터</p>
              <h2>룰 evidence</h2>
            </div>
          </div>
          <dl className="detail-list evidence-list">
            {evidenceEntries.map((entry) => (
              <div key={entry.key}>
                <dt
                  className={entry.known ? undefined : "mono"}
                  title={entry.known ? entry.key : undefined}
                >
                  {entry.label}
                </dt>
                <dd className={entry.mono ? "mono" : undefined}>{entry.value}</dd>
              </div>
            ))}
          </dl>
        </>
      ) : (
        <div className="evidence-empty">
          <DataState
            empty
            emptyMessage="구조화된 룰 근거 데이터가 없습니다 (레거시 이벤트이거나 evidence 미기록)."
          />
        </div>
      )}
    </article>
  );
}

/* ── 트랜잭션 근거 ────────────────────────────── */

function TransactionEvidenceSection({
  event,
  transaction
}: {
  event: DetectionEventDetail;
  transaction: TransactionItem | null;
}) {
  return (
    <article className="panel-card">
      <div className="section-head compact">
        <div>
          <p className="section-kicker">온체인 근거</p>
          <h2>트랜잭션 증거</h2>
        </div>
        {event.transactionId != null ? (
          <a className="ghost-button" href={`#/transactions/${event.transactionId}`}>
            트랜잭션 상세
          </a>
        ) : null}
      </div>

      {transaction ? (
        <dl className="detail-list">
          <div>
            <dt>해시</dt>
            <dd className="mono">{transaction.txHash}</dd>
          </div>
          <div>
            <dt>확정 여부</dt>
            <dd>
              <ConfirmationBadge transaction={transaction} />
            </dd>
          </div>
          <div>
            <dt>금액</dt>
            <dd className="strong-num">{formatAmount(transaction.amount)}</dd>
          </div>
          <div>
            <dt>블록 번호</dt>
            <dd>{transaction.blockNumber}</dd>
          </div>
          <div>
            <dt>체결 시각</dt>
            <dd>{formatFullDate(transaction.timestamp)}</dd>
          </div>
          <div>
            <dt>보낸 주소</dt>
            <dd className="mono">
              <a href={`#/wallets/${encodeURIComponent(transaction.fromAddress)}`}>
                {transaction.fromAddress}
              </a>
            </dd>
          </div>
          <div>
            <dt>받는 주소</dt>
            <dd className="mono">
              {transaction.toAddress ? (
                <a href={`#/wallets/${encodeURIComponent(transaction.toAddress)}`}>
                  {transaction.toAddress}
                </a>
              ) : (
                "-"
              )}
            </dd>
          </div>
        </dl>
      ) : (
        <DataState empty emptyMessage="연결된 트랜잭션 정보가 없습니다." />
      )}

      <dl className="detail-list related-list">
        <div>
          <dt>탐지 지갑</dt>
          <dd className="mono">
            <a href={`#/wallets/${encodeURIComponent(event.walletAddress)}`}>{event.walletAddress}</a>
          </dd>
        </div>
      </dl>
    </article>
  );
}
