/**
 * Platform-neutral WebVTT / SRT subtitle cue sanitization and inline styling parser.
 * Extracts text spans (`<i>`, `<b>`, `<u>`) without depending on React or browser DOM.
 */

export interface SubtitleSpan {
  text: string;
  italic?: boolean;
  bold?: boolean;
  underline?: boolean;
}

const ASS_TAG_RE = /\{\\[^}]*\}/g;
const INLINE_TAG_RE = /<(\/?)(i|b|u)(?:\s[^>]*)?>|<[^>]+>/gi;

export function decodeHtmlEntities(input: string): string {
  return input
    .replace(/&amp;/gi, "&")
    .replace(/&lt;/gi, "<")
    .replace(/&gt;/gi, ">")
    .replace(/&quot;/gi, '"')
    .replace(/&#39;|&apos;/gi, "'")
    .replace(/&nbsp;/gi, " ")
    .replace(/&#(\d+);/g, (_m, dec: string) => {
      const code = Number.parseInt(dec, 10);
      return Number.isFinite(code) && code > 0 && code <= 0x10ffff
        ? String.fromCodePoint(code)
        : "";
    })
    .replace(/&#x([0-9a-f]+);/gi, (_m, hex: string) => {
      const code = Number.parseInt(hex, 16);
      return Number.isFinite(code) && code > 0 && code <= 0x10ffff
        ? String.fromCodePoint(code)
        : "";
    });
}

export function parseSubtitleLine(line: string): SubtitleSpan[] {
  const cleaned = line.replace(ASS_TAG_RE, "");
  const spans: SubtitleSpan[] = [];
  let italic = false;
  let bold = false;
  let underline = false;
  let lastIndex = 0;

  const pushSpan = (text: string) => {
    if (!text) return;
    const prev = spans[spans.length - 1];
    if (
      prev &&
      Boolean(prev.italic) === italic &&
      Boolean(prev.bold) === bold &&
      Boolean(prev.underline) === underline
    ) {
      prev.text += text;
    } else {
      spans.push(buildSpan(text, italic, bold, underline));
    }
  };

  INLINE_TAG_RE.lastIndex = 0;
  let match: RegExpExecArray | null;
  while ((match = INLINE_TAG_RE.exec(cleaned)) !== null) {
    if (match.index > lastIndex) {
      pushSpan(decodeHtmlEntities(cleaned.slice(lastIndex, match.index)));
    }
    const closing = match[1] === "/";
    const tag = match[2]?.toLowerCase();
    if (tag === "i") italic = !closing;
    else if (tag === "b") bold = !closing;
    else if (tag === "u") underline = !closing;
    lastIndex = INLINE_TAG_RE.lastIndex;
  }

  if (lastIndex < cleaned.length) {
    pushSpan(decodeHtmlEntities(cleaned.slice(lastIndex)));
  }

  return spans;
}

function buildSpan(
  text: string,
  italic: boolean,
  bold: boolean,
  underline: boolean,
): SubtitleSpan {
  const span: SubtitleSpan = { text };
  if (italic) span.italic = true;
  if (bold) span.bold = true;
  if (underline) span.underline = true;
  return span;
}

/**
 * Splits a multi-line WebVTT cue into formatted span arrays (empty lines omitted).
 */
export function parseSubtitleCue(rawText: string): SubtitleSpan[][] {
  if (!rawText) return [];
  const lines = rawText.replace(/\r\n/g, "\n").replace(/\r/g, "\n").split("\n");
  const parsed: SubtitleSpan[][] = [];
  for (const rawLine of lines) {
    const trimmed = rawLine.trim();
    if (!trimmed) continue;
    const spans = parseSubtitleLine(trimmed);
    if (spans.length > 0 && spans.some((s) => s.text.trim().length > 0)) {
      parsed.push(spans);
    }
  }
  return parsed;
}
