import { describe, expect, it } from "vitest";
import { nameProblem, suggestedNames, unusedAvatar } from "../profiles/names";
import { guardSession, invalidateSession } from "../profiles/session";
import { activatePersonalData, forgetPersonalData } from "../profiles/storage";

const RECENT = "mirror.ios.recentSearches";

function memoryStore() {
  const data = new Map<string, string>();
  return {
    getItem: (key: string) => data.get(key) ?? null,
    setItem: (key: string, value: string) => void data.set(key, value),
    removeItem: (key: string) => void data.delete(key),
  };
}

describe("per-profile local data", () => {
  it("gives pre-profile data to the original profile and keeps viewers apart", () => {
    const store = memoryStore();
    store.setItem(RECENT, "main");

    activatePersonalData("b", "a", store);
    expect(store.getItem(RECENT)).toBeNull();
    store.setItem(RECENT, "second");

    activatePersonalData("a", "a", store);
    expect(store.getItem(RECENT)).toBe("main");
    activatePersonalData("b", "a", store);
    expect(store.getItem(RECENT)).toBe("second");
  });

  it("leaves nothing behind for a deleted profile", () => {
    const store = memoryStore();
    activatePersonalData("a", "a", store);
    store.setItem(RECENT, "gone");
    forgetPersonalData("a", store);
    activatePersonalData("b", "a", store);
    expect(store.getItem(RECENT)).toBeNull();
  });
});

describe("session guard", () => {
  it("drops replies that arrive after a switch", async () => {
    let settled = false;
    let reply!: (value: string) => void;
    void guardSession(new Promise<string>((resolve) => (reply = resolve))).finally(() => (settled = true));
    invalidateSession();
    reply("previous viewer");
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(settled).toBe(false);
    await expect(guardSession(Promise.resolve(1))).resolves.toBe(1);
  });
});

describe("profile names", () => {
  it("rejects empty and duplicate names and only suggests unused ones", () => {
    expect(nameProblem("   ", [])).toBe("Enter a name");
    expect(nameProblem("  mé ", ["MÉ"])).toBe("That name is already used");
    expect(suggestedNames(["me"])).not.toContain("Me");
    expect(unusedAvatar(["fox"])).toBe("owl");
  });
});
