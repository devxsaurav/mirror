import { describe, expect, it, vi } from "vitest";
import { watchVisibility } from "../profiles/relock";

const tick = () => new Promise((resolve) => setTimeout(resolve, 0));

function setup(locked: boolean, foregrounded: () => Promise<boolean>) {
  const doc = Object.assign(new EventTarget(), { visibilityState: "visible" as DocumentVisibilityState });
  const handlers = {
    locked,
    foregrounded,
    setCovered: vi.fn(),
    flush: vi.fn(async () => {}),
    relock: vi.fn(),
  };
  const stop = watchVisibility(doc, handlers);
  const show = (state: DocumentVisibilityState) => {
    doc.visibilityState = state;
    doc.dispatchEvent(new Event("visibilitychange"));
  };
  return { handlers, show, stop };
}

describe("relock on return", () => {
  it("covers a locked viewer and flushes pending writes when hidden", () => {
    const { handlers, show } = setup(true, async () => false);
    show("hidden");
    expect(handlers.setCovered).toHaveBeenCalledWith(true);
    expect(handlers.flush).toHaveBeenCalledOnce();
  });

  it("uncovers a viewer who is still unlocked", async () => {
    const { handlers, show } = setup(true, async () => false);
    show("visible");
    await tick();
    expect(handlers.setCovered).toHaveBeenLastCalledWith(false);
    expect(handlers.relock).not.toHaveBeenCalled();
  });

  it.each([
    ["the shell relocked", async () => true],
    ["the check fails", async () => Promise.reject(new Error("bridge"))],
  ])("stays covered when %s", async (_name, foregrounded) => {
    const { handlers, show } = setup(true, foregrounded);
    show("visible");
    await tick();
    expect(handlers.relock).toHaveBeenCalledOnce();
    expect(handlers.setCovered).not.toHaveBeenCalledWith(false);
  });

  it("ignores a reply that was overtaken by hiding again or cleanup", async () => {
    for (const interrupt of ["hidden", "stop"] as const) {
      let reply!: (relocked: boolean) => void;
      const { handlers, show, stop } = setup(true, () => new Promise((resolve) => (reply = resolve)));
      show("visible");
      if (interrupt === "stop") stop();
      else show("hidden");
      reply(false);
      await tick();
      expect(handlers.setCovered).not.toHaveBeenCalledWith(false);
      expect(handlers.relock).not.toHaveBeenCalled();
    }
  });
});
