import { describe, expect, it } from "vitest";
import { isPortraitPosterUrl, isVerticalMediaRow } from "../layout.ts";

describe("poster aspect ratio helpers", () => {
  it("recognizes genuine vertical CDN poster URLs as portrait", () => {
    expect(isPortraitPosterUrl("https://imgcdn.kim/poster/v/81234567.jpg")).toBe(true);
    expect(isPortraitPosterUrl("https://imgcdn.kim/hs/v/166/1260000123.jpg")).toBe(true);
    expect(isPortraitPosterUrl("https://imgcdn.kim/pv/v/B09ABC123.jpg")).toBe(true);
    // Proxied URL wrapping a vertical poster URL (URL-encoded and base64url Mirror proxy format)
    expect(
      isPortraitPosterUrl(
        "http://127.0.0.1:41234/img?u=https%3A%2F%2Fimgcdn.kim%2Fhs%2Fv%2F166%2F99.jpg",
      ),
    ).toBe(true);
    const toBase64Url = (value: string) =>
      btoa(value).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
    const portraitB64 = toBase64Url("https://imgcdn.kim/hs/v/166/99.jpg");
    expect(isPortraitPosterUrl(`http://127.0.0.1:41234/img?u=${portraitB64}`)).toBe(true);

    const landscapeB64 = toBase64Url("https://imgcdn.kim/poster/341/99.jpg");
    expect(isPortraitPosterUrl(`http://127.0.0.1:41234/img?u=${landscapeB64}`)).toBe(false);
  });

  it("treats Netflix, Prime, Hotstar landscape URLs and TMDB backdrops as landscape", () => {
    expect(isPortraitPosterUrl("https://imgcdn.kim/poster/341/81234567.jpg")).toBe(false);
    expect(isPortraitPosterUrl("https://imgcdn.kim/pv/341/B09ABC123.jpg")).toBe(false);
    expect(isPortraitPosterUrl("https://imgcdn.kim/poster/h/81234567.jpg")).toBe(false);
    expect(isPortraitPosterUrl("https://imgcdn.kim/poster/c/81234567.jpg")).toBe(false);
    expect(isPortraitPosterUrl("https://imgcdn.kim/pv/c/B09ABC123.jpg")).toBe(false);
    expect(isPortraitPosterUrl("https://imgcdn.kim/hs/h/1260000123.jpg")).toBe(false);
    expect(isPortraitPosterUrl("https://image.tmdb.org/t/p/w780/abc123.jpg")).toBe(false);
  });

  it("defaults empty and unknown URLs to landscape", () => {
    expect(isPortraitPosterUrl("")).toBe(false);
    expect(isPortraitPosterUrl("   ")).toBe(false);
    expect(isPortraitPosterUrl("https://cdn.example/artwork/show.jpg")).toBe(false);
  });

  it("only marks a Home MediaRow vertical when layout is 'v' and items use portrait URLs", () => {
    expect(
      isVerticalMediaRow({
        layout: "v",
        items: [{ ott: "hs", id: "1", poster: "https://imgcdn.kim/hs/v/166/1.jpg" }],
      }),
    ).toBe(true);

    expect(
      isVerticalMediaRow({
        layout: "v",
        items: [{ ott: "nf", id: "2", poster: "https://imgcdn.kim/poster/v/2.jpg" }],
      }),
    ).toBe(true);

    // Guard against landscape URLs mistakenly tagged layout="v"
    expect(
      isVerticalMediaRow({
        layout: "v",
        items: [{ ott: "nf", id: "3", poster: "https://imgcdn.kim/poster/341/3.jpg" }],
      }),
    ).toBe(false);

    expect(
      isVerticalMediaRow({
        layout: "h",
        items: [{ ott: "pv", id: "4", poster: "https://imgcdn.kim/pv/341/4.jpg" }],
      }),
    ).toBe(false);

    expect(isVerticalMediaRow({ layout: "v", items: [] })).toBe(false);
  });
});
