import { describe, expect, it } from "vitest";
import { subtitleHeightPercent, subtitleTextShadow } from "./subtitleStyle";

const base = { fontSize: 24, color: "#ffffff", bgOpacity: 0.72, bottomOffset: 76 };

describe("subtitle appearance", () => {
  it("reaches both edges and keeps older pixel settings where they were", () => {
    expect(subtitleHeightPercent({ ...base, heightPercent: 0 })).toBe(0);
    expect(subtitleHeightPercent({ ...base, heightPercent: 100 })).toBe(100);
    expect(subtitleHeightPercent({ ...base, heightPercent: 140 })).toBe(100);
    expect(subtitleHeightPercent({ ...base, heightPercent: null })).toBe(11);
    expect(subtitleHeightPercent({ ...base, bottomOffset: 180 })).toBe(25);
  });

  it("draws the shadow and the outline independently", () => {
    expect(subtitleTextShadow(base)).toContain("6px");
    expect(subtitleTextShadow({ ...base, shadow: false })).toBe("none");
    const outline = subtitleTextShadow({ ...base, shadow: false, outline: true });
    expect(outline).toContain("em 0 #000");
    expect(outline).not.toContain("6px");
    expect(subtitleTextShadow({ ...base, outline: true })).toContain("6px");
  });
});
