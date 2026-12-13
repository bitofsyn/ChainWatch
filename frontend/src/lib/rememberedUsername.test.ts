import { beforeEach, describe, expect, it, vi } from "vitest";
import { getRememberedUsername, setRememberedUsername } from "./rememberedUsername";

describe("remembered username", () => {
  const values = new Map<string, string>();
  beforeEach(() => {
    values.clear();
    vi.stubGlobal("localStorage", {
      getItem: (key: string) => values.get(key) ?? null,
      setItem: (key: string, value: string) => values.set(key, value),
      removeItem: (key: string) => values.delete(key)
    });
  });
  it("stores only the trimmed username and removes it when unchecked", () => {
    setRememberedUsername(" analyst ", true);
    expect(getRememberedUsername()).toBe("analyst");
    expect([...values.values()]).toEqual(["analyst"]);
    setRememberedUsername("ignored", false);
    expect(getRememberedUsername()).toBe("");
  });
});
