import { describe, expect, it } from "vitest";
import { StallTracker } from "../stallTracker.ts";

describe("StallTracker", () => {
  it("ignores the first load and steps down after a long stall", () => {
    const t = new StallTracker();
    expect(t.tick(true, 0)).toBe(0);
    expect(t.tick(true, 30_000)).toBe(0);
    t.tick(false, 31_000);
    expect(t.tick(true, 40_000)).toBe(0);
    expect(t.tick(true, 47_000)).toBe(0);
    expect(t.tick(true, 48_000)).toBe(2);

    // The same stall after a long smooth stretch is a small problem.
    t.reset();
    t.tick(false, 0);
    t.tick(true, 200_000);
    expect(t.tick(true, 208_000)).toBe(1);
  });

  it("adds up short stalls, but only recent ones", () => {
    const t = new StallTracker();
    t.tick(false, 0);
    for (const at of [10_000, 20_000]) {
      t.tick(true, at);
      t.tick(false, at + 3_000);
    }
    t.tick(true, 30_000);
    expect(t.tick(true, 32_000)).toBe(1);
    t.tick(false, 32_000);
    t.tick(true, 100_000);
    expect(t.tick(true, 105_000)).toBe(0);
  });

  it("gives seeks more time and starts over for a new file", () => {
    const t = new StallTracker();
    t.tick(false, 0);
    t.onSeek();
    t.tick(true, 1_000);
    expect(t.tick(true, 10_000)).toBe(0);
    expect(t.tick(true, 13_000)).toBe(1);
    t.reset();
    expect(t.tick(true, 60_000)).toBe(0);
  });
});
