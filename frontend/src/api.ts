import type {
  AuditLogPage,
  CollectorResult,
  CollectorState,
  DetectionEventDetail,
  DetectionEventItem,
  DetectionEventPage,
  DetectionRules,
  DetectionPolicyPatch,
  EventStats,
  EventStatusUpdateRequest,
  FeedEventItem,
  FeedTransactionItem,
  HealthResponse,
  LoginResult,
  OpsOverview,
  OperationalSettings,
  OperationalSettingsPatch,
  PipelineStatus,
  Role,
  TransactionItem,
  TransactionPage,
  User,
  UserAccountItem,
  UserCreateResult,
  WalletSummary,
  WorkQueue,
  EventActivity,
  BulkStatusRequest,
  BulkStatusResult,
  PolicySuggestion,
  WalletCounterparties
} from "./types";
import { buildEventsQuery, type EventFilters } from "./lib/events";
import { patchJson, postJson, requestJson } from "./lib/http";

// 전송 계층은 lib/http에 있다. 기존 import 경로("../api")가 그대로 동작하도록 다시 내보낸다.
export { ApiError, isServerWakingError, LOGOUT_EVENT, requestJson } from "./lib/http";

export function fetchHealth() {
  return requestJson<HealthResponse>("/api/health");
}

export function fetchEvents(filters: EventFilters = {}, size = 20, page = 0, signal?: AbortSignal) {
  return requestJson<DetectionEventPage>(`/api/events?${buildEventsQuery(filters, size, page)}`, { signal });
}

export function fetchEventDetail(id: number) {
  return requestJson<DetectionEventDetail>(`/api/events/${id}`);
}

export function fetchEventStats(signal?: AbortSignal) {
  return requestJson<EventStats>("/api/events/stats", { signal });
}

export function updateEventStatus(id: number, request: EventStatusUpdateRequest) {
  return patchJson<DetectionEventItem>(`/api/events/${id}/status`, request);
}

export interface AuditLogFilters {
  actor?: string;
  action?: string;
}

/** GET /api/audit-logs — ADMIN 전용, 403이면 ApiError(403) */
export function fetchAuditLogs(filters: AuditLogFilters = {}, size = 20, page = 0) {
  const params = new URLSearchParams({ size: String(size) });
  if (filters.actor && filters.actor.trim()) {
    params.set("actor", filters.actor.trim());
  }
  if (filters.action && filters.action.trim()) {
    params.set("action", filters.action.trim());
  }
  if (page > 0) {
    params.set("page", String(page));
  }
  return requestJson<AuditLogPage>(`/api/audit-logs?${params}`);
}

export function fetchTransaction(id: number) {
  return requestJson<TransactionItem>(`/api/transactions/${id}`);
}

export function fetchTransactions(wallet: string, size = 10, page = 0) {
  const params = new URLSearchParams({ wallet, size: String(size) });
  if (page > 0) {
    params.set("page", String(page));
  }
  return requestJson<TransactionPage>(`/api/transactions?${params}`);
}

export function fetchWalletSummary(address: string) {
  return requestJson<WalletSummary>(`/api/wallets/${encodeURIComponent(address)}`);
}

export function fetchPipelineStatus(signal?: AbortSignal) {
  return requestJson<PipelineStatus>("/api/ops/pipeline", { signal });
}

export function fetchOperationalSettings() {
  return requestJson<OperationalSettings>("/api/admin/operational-settings");
}

export function updateOperationalSettings(input: OperationalSettingsPatch) {
  return patchJson<OperationalSettings>("/api/admin/operational-settings", input);
}

/** GET /api/ops/overview — 운영 대시보드 집계(collector lag, KPI, 시계열, 매트릭스) */
export function fetchOpsOverview(range = "24h", bucket = "1h", signal?: AbortSignal) {
  return requestJson<OpsOverview>(`/api/ops/overview?range=${range}&bucket=${bucket}`, { signal });
}

export function fetchDetectionRules() {
  return requestJson<DetectionRules>("/api/detection/rules");
}

/** PATCH /api/detection/rules/thresholds — 탐지 threshold·주소 목록 런타임 수정 (ADMIN, 부분 수정) */
export function updateDetectionThresholds(patch: DetectionPolicyPatch) {
  return patchJson<DetectionRules>("/api/detection/rules/thresholds", patch);
}

export function fetchRecentEventFeed(limit = 5, signal?: AbortSignal) {
  return requestJson<FeedEventItem[]>(`/api/feed/recent-events?limit=${limit}`, { signal });
}

export function fetchRecentTransactionFeed(limit = 5, signal?: AbortSignal) {
  return requestJson<FeedTransactionItem[]>(`/api/feed/recent-transactions?limit=${limit}`, { signal });
}

export function login(username: string, password: string) {
  return postJson<LoginResult>("/api/auth/login", { username, password });
}

/** 둘러보기: 비밀번호 없이 데모 조회자·분석가 세션을 받는다. */
export function demoLogin(role: "VIEWER" | "ANALYST") {
  return postJson<LoginResult>("/api/auth/demo", { role });
}

/** 현재 세션의 리프레시 토큰을 서버에서 폐기한다(다른 브라우저 세션은 유지). */
export function logoutSession(refreshToken: string) {
  return postJson<void>("/api/auth/logout", { refreshToken }, { allowEmptyResponse: true });
}

export function fetchMe() {
  return requestJson<User>("/api/auth/me");
}

export function changeMyPassword(currentPassword: string, newPassword: string) {
  return patchJson<void>("/api/auth/password", { currentPassword, newPassword }, { allowEmptyResponse: true });
}

export function submitPasswordResetRequest(username: string) {
  return postJson<void>("/api/auth/password-reset-requests", { username }, { allowEmptyResponse: true });
}

export function fetchPasswordResetRequests() {
  return requestJson<import("./types").PasswordResetRequestItem[]>("/api/admin/password-reset-requests");
}

export function approvePasswordResetRequest(id: number) {
  return requestJson<{ request: import("./types").PasswordResetRequestItem; temporaryPassword: string }>(
    `/api/admin/password-reset-requests/${id}/approve`, { method: "PATCH" });
}

export function rejectPasswordResetRequest(id: number, note?: string) {
  return patchJson<import("./types").PasswordResetRequestItem>(`/api/admin/password-reset-requests/${id}/reject`, { note });
}

/** ── 사용자 관리 (ADMIN 전용) ───────────────── */

export function fetchUsers() {
  return requestJson<UserAccountItem[]>("/api/users");
}

export interface UserCreateInput {
  username: string;
  role: Role;
  displayName?: string;
  initialPassword?: string;
}

export function createUser(input: UserCreateInput) {
  return postJson<UserCreateResult>("/api/users", input);
}

export interface UserUpdateInput {
  role?: Role;
  displayName?: string;
  active?: boolean;
}

export function updateUser(id: number, input: UserUpdateInput) {
  return patchJson<UserAccountItem>(`/api/users/${id}`, input);
}

export function resetUserPassword(id: number, newPassword?: string) {
  return postJson<UserCreateResult>(`/api/users/${id}/password-reset`, newPassword ? { newPassword } : {});
}

export function requestAnalysis(eventId: number) {
  return requestJson<DetectionEventDetail["aiReport"]>(`/api/events/${eventId}/analysis`, {
    method: "POST"
  });
}

export function fetchCollectorState() {
  return requestJson<CollectorState>("/api/collector/state");
}

export function collectLatestBlock() {
  return requestJson<CollectorResult>("/api/collector/blocks/latest", { method: "POST" });
}

export function collectBlock(blockNumber: number) {
  return requestJson<CollectorResult>(`/api/collector/blocks/${blockNumber}`, { method: "POST" });
}

/* ── 분석가 업무 ─────────────────────────────── */

export function fetchWorkQueue() {
  return requestJson<WorkQueue>("/api/workqueue");
}

export function fetchEventActivities(eventId: number) {
  return requestJson<EventActivity[]>(`/api/events/${eventId}/activities`);
}

export function addEventComment(eventId: number, text: string) {
  return postJson<EventActivity>(`/api/events/${eventId}/comments`, { text });
}

export function updateEventStatusInBulk(request: BulkStatusRequest) {
  return postJson<BulkStatusResult>("/api/events/bulk-status", request);
}

export function fetchPolicySuggestions() {
  return requestJson<PolicySuggestion[]>("/api/policy-suggestions");
}

export function proposeExcludedAddress(address: string, reason: string, eventId?: number) {
  return postJson<PolicySuggestion>("/api/policy-suggestions", { address, reason, eventId });
}

export function decidePolicySuggestion(id: number, decision: "ACCEPT" | "REJECT" | "REVOKE", note?: string) {
  return patchJson<PolicySuggestion>(`/api/admin/policy-suggestions/${id}`, { decision, note });
}

export function fetchWalletCounterparties(address: string, limit = 10) {
  return requestJson<WalletCounterparties>(
    `/api/wallets/${encodeURIComponent(address)}/counterparties?limit=${limit}`
  );
}
