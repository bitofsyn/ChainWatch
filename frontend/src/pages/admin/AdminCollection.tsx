import { startTransition, useCallback, useEffect, useState } from "react";
import type { FormEvent } from "react";
import {
  ApiError,
  collectBlock,
  collectLatestBlock,
  fetchCollectorState,
  fetchOperationalSettings,
  fetchPipelineStatus
} from "../../api";
import type { CollectorResult, PipelineStatus, OperationalSettings } from "../../types";
import { formatNumber } from "../../lib/opsOverview";
import { OperationalSettingsEditor } from "./OperationalSettingsEditor";
import { COMPONENT_STATUS_LABELS } from "./adminShared";

/** 수집·알림: 수동 블록 수집, 자동 수집 on/off, 웹훅 알림 설정. */
export function AdminCollection() {
  const [lastCollectedBlock, setLastCollectedBlock] = useState<number | null>(null);
  const [settings, setSettings] = useState<OperationalSettings | null>(null);
  const [pipeline, setPipeline] = useState<PipelineStatus | null>(null);
  const [error, setError] = useState<string | null>(null);

  const [blockInput, setBlockInput] = useState("");
  const [collecting, setCollecting] = useState(false);
  const [collectResult, setCollectResult] = useState<CollectorResult | null>(null);
  const [collectError, setCollectError] = useState<string | null>(null);

  const loadStatus = useCallback(async () => {
    try {
      const [stateData, settingsData, pipelineData] = await Promise.all([
        fetchCollectorState(),
        fetchOperationalSettings(),
        fetchPipelineStatus()
      ]);
      startTransition(() => {
        setLastCollectedBlock(stateData.lastCollectedBlock);
        setSettings(settingsData);
        setPipeline(pipelineData);
        setError(null);
      });
    } catch {
      startTransition(() => setError("수집·알림 설정을 불러오지 못했습니다. 백엔드 상태를 확인해주세요."));
    }
  }, []);

  useEffect(() => {
    loadStatus();
  }, [loadStatus]);

  const runCollection = async (action: () => Promise<CollectorResult>) => {
    setCollecting(true);
    setCollectError(null);
    setCollectResult(null);
    try {
      const result = await action();
      setCollectResult(result);
      await loadStatus();
    } catch (cause) {
      const serverMessage = cause instanceof ApiError ? cause.serverMessage : null;
      setCollectError(serverMessage ?? "블록 수집 요청에 실패했습니다. 수집기/노드 상태를 확인해주세요.");
    } finally {
      setCollecting(false);
    }
  };

  const handleCollectBlock = (event: FormEvent) => {
    event.preventDefault();
    const blockNumber = Number(blockInput);
    if (blockInput.trim() === "" || !Number.isInteger(blockNumber) || blockNumber < 0) {
      setCollectError("올바른 블록 번호를 입력해주세요.");
      return;
    }
    runCollection(() => collectBlock(blockNumber));
  };

  const notification = pipeline?.components.find((component) => component.name === "notification");
  const hasBlock = lastCollectedBlock != null && lastCollectedBlock >= 0;

  return (
    <>
      {error ? <div className="banner error">{error}</div> : null}

      <section className="glass-card">
        <div className="section-head compact">
          <div>
            <p className="section-kicker">수동 수집</p>
            <h2>블록 수집 트리거</h2>
          </div>
          <span className="status-pill elevated">
            {hasBlock ? `마지막 수집 #${formatNumber(lastCollectedBlock as number)}` : "수집 이력 없음"}
          </span>
        </div>
        <p className="hint-text">
          이더리움 메인넷 블록 하나를 가져와 저장하고 탐지 규칙을 실행합니다. 블록은 약 12초마다 생기므로, 최신 블록을
          여러 번 수집할 때는 간격을 두고 누르세요.
        </p>

        <div className="admin-actions">
          <button
            type="button"
            className="primary-button"
            disabled={collecting}
            onClick={() => runCollection(collectLatestBlock)}
          >
            {collecting ? "수집 중..." : "최신 블록 수집"}
          </button>

          <form className="block-form" onSubmit={handleCollectBlock}>
            <input
              type="number"
              min="0"
              placeholder="블록 번호"
              value={blockInput}
              onChange={(event) => setBlockInput(event.target.value)}
              aria-label="블록 번호"
            />
            <button type="submit" className="ghost-button" disabled={collecting}>
              특정 블록 수집
            </button>
          </form>
        </div>

        {collectError ? <div className="banner error">{collectError}</div> : null}
        {collectResult ? (
          <div className="banner success">
            블록 {collectResult.blockNumber} 수집 완료 — 트랜잭션 {collectResult.transactionCount}건 중{" "}
            {collectResult.savedTransactionCount}건 저장 ({collectResult.network} / {collectResult.provider}).{" "}
            <a href="#/events">탐지된 이벤트 보기</a>
          </div>
        ) : null}
      </section>

      {settings ? (
        <OperationalSettingsEditor
          settings={settings}
          onSaved={async (updated) => {
            setSettings(updated);
            setPipeline(await fetchPipelineStatus());
          }}
        />
      ) : null}

      {notification ? (
        <section className="glass-card policy-notification">
          <div className="section-head compact">
            <div>
              <p className="section-kicker">알림 정책</p>
              <h2>웹훅 알림 상태</h2>
            </div>
            <span className={`status-pill component-${notification.status.toLowerCase()}`}>
              {COMPONENT_STATUS_LABELS[notification.status] ?? notification.status}
            </span>
          </div>
          <p>{notification.detail}</p>
        </section>
      ) : null}
    </>
  );
}
