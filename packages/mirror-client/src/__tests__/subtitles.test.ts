import { describe, expect, it } from "vitest";
import { decodeHtmlEntities, parseSubtitleCue, parseSubtitleLine } from "../subtitles.ts";

describe("subtitles", () => {
  it("decodes named and numeric HTML entities", () => {
    expect(decodeHtmlEntities("Tom &amp; Jerry &lt;3&gt; &quot;hi&quot; &#39;ok&#39;")).toBe(
      'Tom & Jerry <3> "hi" \'ok\'',
    );
    expect(decodeHtmlEntities("Caf&#233; &#x266a;")).toBe("Café ♪");
  });

  it("ignores out-of-range numeric HTML entities without throwing RangeError", () => {
    expect(decodeHtmlEntities("safe &#9999999999; &#1114112; &#0; text")).toBe("safe    text");
    expect(decodeHtmlEntities("hex &#x110000; &#xFFFFFFFF; &#x0; ok")).toBe("hex    ok");
    expect(decodeHtmlEntities("emoji &#128512; &#x1F600;")).toBe("emoji 😀 😀");
    expect(() => decodeHtmlEntities("max &#x10ffff; over &#x110000;")).not.toThrow();
  });

  it("parses inline italic, bold, and underline tags and strips ASS/unknown tags", () => {
    const spans = parseSubtitleLine("{\\an8}<i>Hello</i> <b><u>world</u></b> <c.yellow>!</c>");
    expect(spans).toEqual([
      { text: "Hello", italic: true },
      { text: " " },
      { text: "world", bold: true, underline: true },
      { text: " !" },
    ]);
  });

  it("splits multiline cues and omits blank lines", () => {
    const lines = parseSubtitleCue("  <i>Line one</i>\r\n\r\nLine &amp; two  ");
    expect(lines).toEqual([
      [{ text: "Line one", italic: true }],
      [{ text: "Line & two" }],
    ]);
  });
});
