import { startTransition, useEffect, useState } from "react";
import { ApiError, fetchEvents, requestAnalysis } from "../../api";
import type { DetectionEventItem } from "../../types";
import { formatEventType, shortenAddress } from "../../lib/format";
import { RiskBadge } from "../../components/RiskBadge";
import { StatusBadge } from "../../components/StatusBadge";

export function AdminReanalysis() {
  const [events, setEvents] = useState<DetectionEventItem[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [runningId, setRunningId] = useState<number | null>(null);
  const [results, setResults] = useState<Record<number, string>>({});

  useEffect(() => {
    let active = true;

    async function load() {
      try {
        const [criticalPage, highPage] = await Promise.all([
          fetchEvents({ riskLevel: "CRITICAL" }, 10),
          fetchEvents({ riskLevel: "HIGH" }, 10)
        ]);
        if (!active) {
          return;
        }
        // 이미 종결한 이벤트는 다시 분석할 이유가 없으므로 처리 중인 것만 보여준다.
        const merged = [...criticalPage.content, ...highPage.content]
          .filter((item) => item.status !== "RESOLVED" && item.status !== "FALSE_POSITIVE")
          .sort((a, b) => b.riskScore - a.riskScore || b.detectedAt.localeCompare(a.detectedAt));
        startTransition(() => {
          setEvents(merged);
          setError(null);
          setLoading(false);
        });
      } catch {
        if (!active) {
          return;
        }
        startTransition(() => {
          setError("고위험 이벤트 조회에 실패했습니다.");
          setLoading(false);
        });
      }
    }

    load();
    return () => {
      active = false;
    };
  }, []);

  const handleReanalyze = async (eventId: number) => {
    setRunningId(eventId);
    setResults((current) => ({ ...current, [eventId]: "" }));
    try {
      await requestAnalysis(eventId);
      setResults((current) => ({ ...current, [eventId]: "분석 완료" }));
    } catch (cause) {
      if (cause instanceof ApiError && cause.status === 403) {
        setResults((current) => ({ ...current, [eventId]: "권한이 없습니다" }));
        return;
      }
      const serverMessage = cause instanceof ApiError ? cause.serverMessage : null;
      setResults((current) => ({
        ...current,
        [eventId]: serverMessage ?? "분석 실패"
      }));
    } finally {
      setRunningId(null);
    }
  };

  return (
    <>
      <p className="hint-text">
아직 종결하지 않은 치명·높음 등급 이벤트에 대해 AI 분석을 다시 실행합니다. 분석 결과는 각 이벤트
        상세 페이지의 AI 해설 섹션에 반영됩니다.
      </p>

      {error ? <div className="banner error">{error}</div> : null}
      {loading ? <div className="empty-state">불러오는 중...</div> : null}
      {!loading && events.length === 0 ? (
        <div className="empty-state">재분석 대상 고위험 이벤트가 없습니다.</div>
      ) : null}

      <section className="glass-card">
        <div className="table-wrap">
          {events.map((row) => (
            <div className="event-row detailed" key={row.id}>
              <div>
                <div className="badge-group">
                  <RiskBadge riskLevel={row.riskLevel} riskScore={row.riskScore} />
                  <StatusBadge status={row.status} />
                </div>
                <h3>
                  <a href={`#/events/${row.id}`}>
                    #{row.id} {formatEventType(row.eventType)}
                  </a>
                </h3>
              </div>
              <p>
                <span className="mono">{shortenAddress(row.walletAddress)}</span> · {row.summary}
              </p>
              <div className="wallet-col">
                <button
                  type="button"
                  className="ghost-button"
                  disabled={runningId !== null}
                  onClick={() => handleReanalyze(row.id)}
                >
                  {runningId === row.id ? "분석 중..." : "재분석"}
                </button>
                {results[row.id] ? <small>{results[row.id]}</small> : null}
              </div>
            </div>
          ))}
        </div>
      </section>
    </>
  );
}
