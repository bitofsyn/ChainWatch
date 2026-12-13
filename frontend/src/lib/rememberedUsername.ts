const KEY = "chainwatch-remembered-username";

export function getRememberedUsername(): string { return localStorage.getItem(KEY) ?? ""; }
export function setRememberedUsername(username: string, remember: boolean) {
  if (remember) localStorage.setItem(KEY, username.trim());
  else localStorage.removeItem(KEY);
}
