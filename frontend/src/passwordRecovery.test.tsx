// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import App from "./App";
import { AuthProvider } from "./contexts/AuthContext";
import { getAccessToken, getRefreshToken } from "./lib/auth";
import { LoginPage } from "./pages/LoginPage";
import { PasswordResetRequestsPanel } from "./pages/admin/PasswordResetRequestsPanel";
import type { PasswordResetRequestItem } from "./types";

const resetPath = "/api/auth/password-reset-requests";
const adminPath = "/api/admin/password-reset-requests";
const pendingRequest: PasswordResetRequestItem = {
  id: 42,
  username: "analyst",
  displayName: "Analyst",
  status: "PENDING",
  createdAt: "2026-12-14T00:00:00Z",
  expiresAt: "2026-12-15T00:00:00Z",
  reviewedAt: null,
  reviewedBy: null,
  reviewNote: null
};
const approvePath = `${adminPath}/${pendingRequest.id}/approve`;
const fetchMock = vi.fn<typeof fetch>();

beforeEach(() => {
  window.history.replaceState(null, "", "/");
  sessionStorage.clear();
  localStorage.clear();
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

function openResetDialog() {
  render(<AuthProvider><LoginPage nextPath="/" /></AuthProvider>);
  fireEvent.click(screen.getByRole("button", { name: "비밀번호를 잊으셨나요?" }));
  const dialog = within(screen.getByRole("dialog", { name: "비밀번호 초기화 요청" }));
  fireEvent.change(dialog.getByLabelText("아이디"), { target: { value: " analyst " } });
  return dialog;
}

describe("로그인 화면의 비밀번호 초기화 요청", () => {
  it("빈 202 응답을 접수로 처리하고 계정 존재 여부를 드러내지 않는다", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 202 }));
    const dialog = openResetDialog();
    fireEvent.click(dialog.getByRole("button", { name: "초기화 요청" }));

    expect(await dialog.findByRole("status")).toHaveProperty(
      "textContent", expect.stringContaining("계정이 유효한 경우")
    );
    expect(fetchMock).toHaveBeenCalledExactlyOnceWith(resetPath, expect.objectContaining({
      method: "POST",
      body: JSON.stringify({ username: "analyst" })
    }));
  });

  it("요청 실패를 대화상자 안에 표시하고 다시 요청할 수 있다", async () => {
    fetchMock.mockResolvedValueOnce(Response.json({ message: "Failed" }, { status: 500 }));
    const dialog = openResetDialog();
    fireEvent.click(dialog.getByRole("button", { name: "초기화 요청" }));

    expect(await dialog.findByRole("alert")).toHaveProperty(
      "textContent", expect.stringContaining("다시 시도")
    );
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 202 }));
    fireEvent.click(dialog.getByRole("button", { name: "초기화 요청" }));
    expect(await dialog.findByRole("status")).toBeTruthy();
    expect(dialog.queryByRole("alert")).toBeNull();
  });
});

describe("로그인 시도 제한", () => {
  it.each([
    [{ "Retry-After": "840" }, "약 14분 뒤에"],
    [{ "Retry-After": "30" }, "30초 뒤에"],
    [{}, "잠시 뒤에"]
  ])("429를 받으면 다시 시도하지 않고 기다릴 시간을 안내한다 %o", async (headers, expected) => {
    fetchMock.mockResolvedValue(Response.json(
      { code: "LOGIN_RATE_LIMITED", message: "Too many login attempts. Try again later" },
      { status: 429, headers: headers as Record<string, string> }
    ));
    render(<AuthProvider><LoginPage nextPath="/" /></AuthProvider>);
    fireEvent.change(screen.getByLabelText("아이디"), { target: { value: "admin" } });
    fireEvent.change(screen.getByLabelText("비밀번호", { exact: true }), { target: { value: "wrong" } });
    fireEvent.click(screen.getByRole("button", { name: "로그인" }));

    expect((await screen.findByRole("alert")).textContent).toContain(expected);
    // 서버 깨우기 요청도 보내지 않는다.
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual(["/api/auth/login"]);
  });
});

describe("관리자의 초기화 요청 승인", () => {
  beforeEach(() => {
    vi.spyOn(window, "confirm").mockReturnValue(true);
  });

  it("승인 응답을 기다리는 동안 중복 클릭을 막고 결과를 한 번 표시한다", async () => {
    const approved = { ...pendingRequest, status: "APPROVED" };
    const otherRequest = { ...pendingRequest, id: 43, username: "other-analyst" };
    fetchMock.mockResolvedValueOnce(Response.json([pendingRequest, otherRequest]));
    let finishApproval!: (response: Response) => void;
    fetchMock.mockReturnValueOnce(new Promise<Response>((resolve) => { finishApproval = resolve; }));
    fetchMock.mockResolvedValueOnce(Response.json([approved, otherRequest]));
    render(<PasswordResetRequestsPanel />);
    const row = within(await screen.findByRole("row", { name: /^analyst/ }));
    const otherRow = within(screen.getByRole("row", { name: /^other-analyst/ }));
    const approve = row.getByRole<HTMLButtonElement>("button", { name: "본인 확인 후 승인" });
    const reject = row.getByRole<HTMLButtonElement>("button", { name: "거절" });
    const otherApprove = otherRow.getByRole<HTMLButtonElement>("button", { name: "본인 확인 후 승인" });

    fireEvent.click(approve);
    expect(approve.disabled).toBe(true);
    expect(reject.disabled).toBe(true);
    expect(otherApprove.disabled).toBe(true);
    fireEvent.click(approve);
    fireEvent.click(otherApprove);
    expect(window.confirm).toHaveBeenCalledTimes(1);
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(fetchMock).toHaveBeenNthCalledWith(2, approvePath, expect.objectContaining({ method: "PATCH" }));

    finishApproval(Response.json({ request: approved, temporaryPassword: "temporary-test-password" }));
    const status = await screen.findByRole("status");
    expect(within(status).getByText("temporary-test-password")).toBeTruthy();
    expect(within(status).getByText("analyst")).toBeTruthy();
    await waitFor(() => expect(otherApprove.disabled).toBe(false));
    expect(screen.queryByRole("row", { name: /^analyst/ })).toBeNull();
    expect(fetchMock).toHaveBeenNthCalledWith(3, adminPath, expect.anything());
  });

  it.each([404, 409])("%i 응답을 받으면 현재 목록을 다시 조회한다", async (status) => {
    fetchMock.mockResolvedValueOnce(Response.json([pendingRequest]));
    fetchMock.mockResolvedValueOnce(Response.json({}, { status }));
    fetchMock.mockResolvedValueOnce(Response.json([]));
    render(<PasswordResetRequestsPanel />);
    fireEvent.click(await screen.findByRole("button", { name: "본인 확인 후 승인" }));

    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent", expect.stringContaining("이미 처리되었거나 만료된 요청")
    );
    expect(await screen.findByText("대기 중인 요청이 없습니다.")).toBeTruthy();
    expect(fetchMock).toHaveBeenNthCalledWith(3, adminPath, expect.anything());
    expect(screen.queryByRole("status")).toBeNull();
  });

  it("서버 오류 시 임시 비밀번호를 표시하지 않고 다시 승인할 수 있게 한다", async () => {
    fetchMock.mockResolvedValueOnce(Response.json([pendingRequest]));
    fetchMock.mockResolvedValueOnce(Response.json({}, { status: 500 }));
    render(<PasswordResetRequestsPanel />);
    const approve = await screen.findByRole<HTMLButtonElement>("button", { name: "본인 확인 후 승인" });
    fireEvent.click(approve);

    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent", expect.stringContaining("승인하지 못했습니다")
    );
    expect(approve.disabled).toBe(false);
    expect(screen.queryByRole("status")).toBeNull();
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });
});

it("임시 비밀번호 로그인 후 업무 경로를 차단하고 비밀번호 변경 후 다시 로그인시킨다", async () => {
  window.history.replaceState(null, "", "/#/login?next=%2Fevents");
  fetchMock.mockResolvedValueOnce(Response.json({
    accessToken: "temporary-access",
    refreshToken: "temporary-refresh",
    user: { username: "forced-change-test", displayName: "Analyst", role: "ANALYST", passwordChangeRequired: true }
  }));
  render(<AuthProvider><App /></AuthProvider>);
  fireEvent.change(screen.getByLabelText("아이디"), { target: { value: "forced-change-test" } });
  fireEvent.change(screen.getByLabelText("비밀번호", { exact: true }), { target: { value: "test-temporary" } });
  fireEvent.click(screen.getByRole("button", { name: "로그인" }));

  const dialog = await screen.findByRole("dialog", { name: "비밀번호 변경" });
  const fields = within(dialog);
  expect(window.location.hash).toBe("#/events");
  expect(await screen.findByText("비밀번호를 변경하면 서비스를 이용할 수 있습니다.")).toBeTruthy();
  expect(screen.queryByRole("heading", { name: "이상 거래" })).toBeNull();
  expect(fields.queryByRole("button", { name: /닫기|취소/ })).toBeNull();
  fireEvent.keyDown(window, { key: "Escape" });
  fireEvent.mouseDown(dialog.parentElement!);
  expect(screen.getByRole("dialog", { name: "비밀번호 변경" })).toBe(dialog);

  fireEvent.change(fields.getByLabelText("현재 비밀번호", { exact: true }), { target: { value: "test-temporary" } });
  fireEvent.change(fields.getByLabelText("새 비밀번호", { exact: true }), { target: { value: "test-updated" } });
  fireEvent.change(fields.getByLabelText("새 비밀번호 확인", { exact: true }), { target: { value: "test-updated" } });
  fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
  fireEvent.click(fields.getByRole("button", { name: "비밀번호 변경" }));

  expect(await screen.findByText("비밀번호가 변경되었습니다. 새 비밀번호로 다시 로그인해주세요.")).toBeTruthy();
  await waitFor(() => expect(window.location.hash).toBe("#/login"));
  expect(screen.queryByRole("dialog", { name: "비밀번호 변경" })).toBeNull();
  expect(getAccessToken()).toBeNull();
  expect(getRefreshToken()).toBeNull();
  expect(fetchMock.mock.calls.map(([path]) => path)).toEqual(["/api/auth/login", "/api/auth/password"]);
  expect(fetchMock).toHaveBeenLastCalledWith("/api/auth/password", expect.objectContaining({
    method: "PATCH",
    body: JSON.stringify({ currentPassword: "test-temporary", newPassword: "test-updated" })
  }));
});
