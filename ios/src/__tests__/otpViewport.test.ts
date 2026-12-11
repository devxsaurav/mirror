import { describe, expect, it } from "vitest";
import { computeOtpViewportLayout } from "../layout.ts";

describe("OTP modal visualViewport layout", () => {
  it("centers inside normal full-height viewport when keyboard is closed", () => {
    const layout = computeOtpViewportLayout(852, { height: 852, offsetTop: 0 });
    expect(layout).toEqual({
      topPx: 0,
      heightPx: 852,
      keyboardHeightPx: 0,
      isCompact: false,
      align: "center",
    });
  });

  it("switches to top-aligned compact layout when iOS keyboard shrinks visualViewport", () => {
    // iPhone SE (667pt) with ~300pt iOS software keyboard
    const se = computeOtpViewportLayout(667, { height: 367, offsetTop: 0 });
    expect(se).toEqual({
      topPx: 0,
      heightPx: 367,
      keyboardHeightPx: 300,
      isCompact: true,
      align: "start",
    });

    // iPhone 15 Pro Max (932pt) with ~346pt keyboard still top-aligns above keyboard
    const proMax = computeOtpViewportLayout(932, { height: 586, offsetTop: 0 });
    expect(proMax).toEqual({
      topPx: 0,
      heightPx: 586,
      keyboardHeightPx: 346,
      isCompact: true,
      align: "start",
    });
  });

  it("preserves visualViewport offsetTop when WKWebView scrolls input into view", () => {
    const layout = computeOtpViewportLayout(852, { height: 516, offsetTop: 48.4 });
    expect(layout).toEqual({
      topPx: 48,
      heightPx: 516,
      keyboardHeightPx: 336,
      isCompact: true,
      align: "start",
    });
  });

  it("clamps negative offsetTop to zero", () => {
    const layout = computeOtpViewportLayout(852, { height: 520, offsetTop: -12 });
    expect(layout.topPx).toBe(0);
    expect(layout.heightPx).toBe(520);
  });

  it("falls back cleanly when visualViewport is unavailable", () => {
    expect(computeOtpViewportLayout(844, null)).toEqual({
      topPx: 0,
      heightPx: 844,
      keyboardHeightPx: 0,
      isCompact: false,
      align: "center",
    });

    expect(computeOtpViewportLayout(480, undefined)).toEqual({
      topPx: 0,
      heightPx: 480,
      keyboardHeightPx: 0,
      isCompact: true,
      align: "start",
    });
  });

  it("handles non-finite or zero heights safely", () => {
    expect(computeOtpViewportLayout(Number.NaN, null)).toEqual({
      topPx: 0,
      heightPx: 667,
      keyboardHeightPx: 0,
      isCompact: false,
      align: "center",
    });

    expect(computeOtpViewportLayout(800, { height: 0, offsetTop: 20 })).toEqual({
      topPx: 0,
      heightPx: 800,
      keyboardHeightPx: 0,
      isCompact: false,
      align: "center",
    });
  });
});
