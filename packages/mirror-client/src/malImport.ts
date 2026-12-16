import type { MalBatchMapResponse, MalMappedAnime, WatchlistItem } from "./types.ts";

// ---------------------------------------------------------------------------
// Limits & constants
// ---------------------------------------------------------------------------

/** Maximum allowed size of a compressed `.xml.gz` upload (5 MiB). */
export const MAX_MAL_COMPRESSED_BYTES = 5 * 1024 * 1024;

/** Maximum allowed size of an uncompressed or decompressed MAL XML document (20 MiB). */
export const MAX_MAL_XML_BYTES = 20 * 1024 * 1024;

/** Maximum number of `<anime>` entries accepted in one export file. */
export const MAX_MAL_ENTRIES = 10_000;

/** AniList GraphQL `Page(perPage: 50)` batch ceiling for `idMal_in`. */
export const MAL_BATCH_SIZE = 50;

/** Default polite delay between consecutive AniList batches (ms). */
export const DEFAULT_MAL_BATCH_DELAY_MS = 850;

/** Local storage key for locally imported MAL watching/completed entries (no PII). */
export const MAL_IMPORTED_LIST_STORAGE_KEY = "mirror.anime.malImport.v1";

// ---------------------------------------------------------------------------
// Public types
// ---------------------------------------------------------------------------

export type MalStatus =
  | "plan_to_watch"
  | "watching"
  | "completed"
  | "on_hold"
  | "dropped"
  | "unknown";

export type MalImportableStatus = "plan_to_watch" | "watching" | "completed";
export type MalLocalStatus = "watching" | "completed";

export type MalImportErrorCode =
  | "empty_file"
  | "file_too_large"
  | "gzip_too_large"
  | "gzip_unsupported"
  | "invalid_gzip"
  | "invalid_xml"
  | "unsafe_xml"
  | "manga_export"
  | "too_many_entries";

export class MalImportError extends Error {
  readonly code: MalImportErrorCode;

  constructor(code: MalImportErrorCode, message: string) {
    super(message);
    this.name = "MalImportError";
    this.code = code;
  }
}

export interface MalAnimeEntry {
  malId: number;
  title: string;
  seriesType: string;
  totalEpisodes: number;
  watchedEpisodes: number;
  status: MalImportableStatus;
  score: number | null;
}

export type MalSkipReason =
  | "status_on_hold"
  | "status_dropped"
  | "unsupported_status"
  | "duplicate_in_file"
  | "invalid_id"
  | "duplicate_anilist_mapping";

export interface MalSkippedEntry {
  malId: number | null;
  title: string;
  rawStatus: string;
  reason: MalSkipReason;
}

export type MalUnmatchedReason =
  | "not_found_on_anilist"
  | "rate_limited"
  | "network_error"
  | "bookmark_save_failed"
  | "cancelled";

export interface MalUnmatchedEntry {
  entry: MalAnimeEntry;
  reason: MalUnmatchedReason;
}

export interface ParsedMalExport {
  planToWatch: MalAnimeEntry[];
  watching: MalAnimeEntry[];
  completed: MalAnimeEntry[];
  skipped: MalSkippedEntry[];
  totalRawEntries: number;
  duplicateCount: number;
}

export interface MalImportSelection {
  includePlanToWatch: boolean;
  includeWatching: boolean;
  includeCompleted: boolean;
}

export interface MalImportPreview {
  planToWatchCount: number;
  watchingCount: number;
  completedCount: number;
  selectedCount: number;
  duplicateCount: number;
  skippedOnHoldCount: number;
  skippedDroppedCount: number;
  skippedOtherCount: number;
  totalSkippedCount: number;
  alreadyInLocalListCount: number;
  sampleEntries: MalAnimeEntry[];
}

export interface ImportedMalEntry {
  malId: number;
  anilistId: number;
  title: string;
  status: MalLocalStatus;
  watchedEpisodes: number;
  totalEpisodes: number;
  score: number | null;
  poster: string;
  year: string;
  format: string;
  importedAt: number;
}

export interface MalImportProgress {
  phase: "mapping" | "rate_limit_wait" | "saving";
  completedBatches: number;
  totalBatches: number;
  processedEntries: number;
  totalEntries: number;
  matchedCount: number;
  waitSeconds?: number;
}

export interface MalImportResult {
  bookmarksAdded: number;
  bookmarksAlreadyPresent: number;
  watchingSaved: number;
  completedSaved: number;
  dedupedCount: number;
  skipped: MalSkippedEntry[];
  unmatched: MalUnmatchedEntry[];
  cancelled: boolean;
}

export interface MalFileLike {
  name: string;
  size: number;
  arrayBuffer(): Promise<ArrayBuffer>;
}

export interface MalAbortSignalLike {
  readonly aborted: boolean;
  addEventListener?: (type: string, listener: () => void, options?: { once?: boolean }) => void;
  removeEventListener?: (type: string, listener: () => void) => void;
}

export interface MalStorageLike {
  getItem(key: string): string | null;
  setItem(key: string, value: string): void;
  removeItem?: (key: string) => void;
}

// ---------------------------------------------------------------------------
// Minimal ambient runtime accessors (compatible with ES2021 + non-DOM tsconfig)
// ---------------------------------------------------------------------------

interface StreamReaderLike {
  read(): Promise<{ done: boolean; value?: Uint8Array }>;
  cancel(reason?: unknown): Promise<void>;
  releaseLock?: () => void;
}

interface ReadableStreamLike {
  getReader(): StreamReaderLike;
  pipeThrough?(transform: unknown): ReadableStreamLike;
}

interface GlobalRuntime {
  localStorage?: MalStorageLike;
  setTimeout?: (cb: () => void, ms: number) => unknown;
  clearTimeout?: (id: unknown) => void;
  TextDecoder?: new (
    label?: string,
    options?: { fatal?: boolean; ignoreBOM?: boolean },
  ) => { decode(input?: Uint8Array): string };
  DecompressionStream?: new (format: string) => unknown;
  ReadableStream?: new (underlyingSource: {
    start(controller: { enqueue(chunk: Uint8Array): void; close(): void }): void;
  }) => ReadableStreamLike;
}

function getRuntime(): GlobalRuntime {
  return globalThis as unknown as GlobalRuntime;
}

function decodeUtf8Strict(bytes: Uint8Array): string {
  const runtime = getRuntime();
  if (typeof runtime.TextDecoder === "function") {
    try {
      return new runtime.TextDecoder("utf-8", { fatal: true }).decode(bytes);
    } catch {
      throw new MalImportError("invalid_xml", "File is not valid UTF-8 XML.");
    }
  }
  // Minimal pure-JS UTF-8 decoder fallback (only used in runtimes without TextDecoder).
  let out = "";
  let i = 0;
  while (i < bytes.length) {
    const b0 = bytes[i++];
    if (b0 < 0x80) {
      out += String.fromCharCode(b0);
    } else if ((b0 & 0xe0) === 0xc0 && i < bytes.length) {
      const b1 = bytes[i++];
      if ((b1 & 0xc0) !== 0x80) {
        throw new MalImportError("invalid_xml", "File is not valid UTF-8 XML.");
      }
      out += String.fromCharCode(((b0 & 0x1f) << 6) | (b1 & 0x3f));
    } else if ((b0 & 0xf0) === 0xe0 && i + 1 < bytes.length) {
      const b1 = bytes[i++];
      const b2 = bytes[i++];
      if ((b1 & 0xc0) !== 0x80 || (b2 & 0xc0) !== 0x80) {
        throw new MalImportError("invalid_xml", "File is not valid UTF-8 XML.");
      }
      out += String.fromCharCode(((b0 & 0x0f) << 12) | ((b1 & 0x3f) << 6) | (b2 & 0x3f));
    } else if ((b0 & 0xf8) === 0xf0 && i + 2 < bytes.length) {
      const b1 = bytes[i++];
      const b2 = bytes[i++];
      const b3 = bytes[i++];
      if ((b1 & 0xc0) !== 0x80 || (b2 & 0xc0) !== 0x80 || (b3 & 0xc0) !== 0x80) {
        throw new MalImportError("invalid_xml", "File is not valid UTF-8 XML.");
      }
      const cp =
        ((b0 & 0x07) << 18) | ((b1 & 0x3f) << 12) | ((b2 & 0x3f) << 6) | (b3 & 0x3f);
      out += String.fromCodePoint(cp);
    } else {
      throw new MalImportError("invalid_xml", "File is not valid UTF-8 XML.");
    }
  }
  return out;
}

// ---------------------------------------------------------------------------
// File reading, size validation & bounded gzip decompression
// ---------------------------------------------------------------------------

export function isGzipBytes(bytes: Uint8Array): boolean {
  return bytes.length >= 2 && bytes[0] === 0x1f && bytes[1] === 0x8b;
}

function isZipBytes(bytes: Uint8Array): boolean {
  return (
    bytes.length >= 4 &&
    bytes[0] === 0x50 &&
    bytes[1] === 0x4b &&
    bytes[2] === 0x03 &&
    bytes[3] === 0x04
  );
}

/**
 * Decompresses gzip bytes using Web Streams `DecompressionStream("gzip")` while enforcing
 * a hard streaming output cap (`maxBytes`) to defend against gzip bombs.
 */
export async function decompressGzipBounded(
  compressed: Uint8Array,
  maxBytes = MAX_MAL_XML_BYTES,
): Promise<Uint8Array> {
  if (!isGzipBytes(compressed)) {
    throw new MalImportError("invalid_gzip", "File does not have a valid gzip header.");
  }
  const runtime = getRuntime();
  if (
    typeof runtime.DecompressionStream !== "function" ||
    typeof runtime.ReadableStream !== "function"
  ) {
    throw new MalImportError(
      "gzip_unsupported",
      "This device cannot decompress .xml.gz directly. Unzip the file to .xml and try again.",
    );
  }

  let reader: StreamReaderLike | null = null;
  try {
    const source = new runtime.ReadableStream({
      start(controller) {
        controller.enqueue(compressed);
        controller.close();
      },
    });
    if (typeof source.pipeThrough !== "function") {
      throw new MalImportError(
        "gzip_unsupported",
        "This device cannot decompress .xml.gz directly. Unzip the file to .xml and try again.",
      );
    }
    const decompressedStream = source.pipeThrough(new runtime.DecompressionStream("gzip"));
    reader = decompressedStream.getReader();

    const chunks: Uint8Array[] = [];
    let total = 0;

    while (true) {
      const next = await reader.read();
      if (next.done) break;
      const chunk = next.value;
      if (!chunk || chunk.byteLength === 0) continue;
      total += chunk.byteLength;
      if (total > maxBytes) {
        await reader.cancel().catch(() => {});
        throw new MalImportError(
          "gzip_too_large",
          `Decompressed XML exceeds the ${Math.round(maxBytes / (1024 * 1024))} MB safety limit.`,
        );
      }
      chunks.push(chunk);
    }

    const out = new Uint8Array(total);
    let offset = 0;
    for (const chunk of chunks) {
      out.set(chunk, offset);
      offset += chunk.byteLength;
    }
    return out;
  } catch (err) {
    if (err instanceof MalImportError) {
      throw err;
    }
    throw new MalImportError(
      "invalid_gzip",
      "Could not decompress .xml.gz file. Check that it is an unmodified MyAnimeList export.",
    );
  } finally {
    try {
      reader?.releaseLock?.();
    } catch {
      // ignore reader cleanup error
    }
  }
}

export interface ReadMalFileOptions {
  maxCompressedBytes?: number;
  maxXmlBytes?: number;
  decompressGzip?: (bytes: Uint8Array, maxBytes: number) => Promise<Uint8Array>;
}

/**
 * Validates size, safely decompresses `.xml.gz` (with gzip-bomb protection), and returns
 * the decoded UTF-8 XML string.
 */
export async function readMalImportBytes(
  rawBytes: Uint8Array,
  fileName: string,
  options?: ReadMalFileOptions,
): Promise<string> {
  const maxCompressed = options?.maxCompressedBytes ?? MAX_MAL_COMPRESSED_BYTES;
  const maxXml = options?.maxXmlBytes ?? MAX_MAL_XML_BYTES;
  const lowerName = (fileName || "").trim().toLowerCase();

  if (rawBytes.byteLength === 0) {
    throw new MalImportError("empty_file", "Selected file is empty.");
  }

  if (isZipBytes(rawBytes)) {
    throw new MalImportError(
      "invalid_xml",
      "ZIP archives are not supported. Select an official MAL .xml or .xml.gz export.",
    );
  }

  const looksGzipByName = lowerName.endsWith(".gz");
  const hasGzipMagic = isGzipBytes(rawBytes);

  let xmlBytes: Uint8Array;
  if (looksGzipByName || hasGzipMagic) {
    if (rawBytes.byteLength > maxCompressed) {
      throw new MalImportError(
        "file_too_large",
        `Compressed .xml.gz file exceeds the ${Math.round(maxCompressed / (1024 * 1024))} MB limit.`,
      );
    }
    if (!hasGzipMagic) {
      throw new MalImportError(
        "invalid_gzip",
        "File ends with .gz but is not a valid gzip archive.",
      );
    }
    const decompress = options?.decompressGzip ?? decompressGzipBounded;
    xmlBytes = await decompress(rawBytes, maxXml);
  } else {
    if (rawBytes.byteLength > maxXml) {
      throw new MalImportError(
        "file_too_large",
        `XML file exceeds the ${Math.round(maxXml / (1024 * 1024))} MB limit.`,
      );
    }
    xmlBytes = rawBytes;
  }

  if (xmlBytes.byteLength === 0) {
    throw new MalImportError("empty_file", "XML content is empty.");
  }

  // Reject binary payloads containing NUL bytes in header region.
  const probeLen = Math.min(xmlBytes.byteLength, 4096);
  for (let i = 0; i < probeLen; i++) {
    if (xmlBytes[i] === 0) {
      throw new MalImportError("invalid_xml", "Selected file does not contain valid XML text.");
    }
  }

  const text = decodeUtf8Strict(xmlBytes);
  return text.charCodeAt(0) === 0xfeff ? text.slice(1) : text;
}

export async function readMalImportFile(
  file: MalFileLike,
  options?: ReadMalFileOptions,
): Promise<string> {
  const maxCompressed = options?.maxCompressedBytes ?? MAX_MAL_COMPRESSED_BYTES;
  const maxXml = options?.maxXmlBytes ?? MAX_MAL_XML_BYTES;
  const lowerName = (file.name || "").trim().toLowerCase();

  if (file.size <= 0) {
    throw new MalImportError("empty_file", "Selected file is empty.");
  }
  const sizeCap = lowerName.endsWith(".gz") ? maxCompressed : maxXml;
  if (file.size > sizeCap) {
    throw new MalImportError(
      "file_too_large",
      `File exceeds the ${Math.round(sizeCap / (1024 * 1024))} MB limit.`,
    );
  }

  const buffer = await file.arrayBuffer();
  return readMalImportBytes(new Uint8Array(buffer), file.name, options);
}

// ---------------------------------------------------------------------------
// Safe strict MAL XML parser (zero DOMParser, no DTDs, no custom entities)
// ---------------------------------------------------------------------------

function isXmlWhitespace(code: number): boolean {
  return code === 0x20 || code === 0x09 || code === 0x0a || code === 0x0d;
}

function isValidXmlCodePoint(cp: number): boolean {
  return (
    cp === 0x09 ||
    cp === 0x0a ||
    cp === 0x0d ||
    (cp >= 0x20 && cp <= 0xd7ff) ||
    (cp >= 0xe000 && cp <= 0xfffd) ||
    (cp >= 0x10000 && cp <= 0x10ffff)
  );
}

function decodeSafeXmlText(raw: string): string {
  if (raw.indexOf("&") === -1) return raw;
  let out = "";
  let i = 0;
  while (i < raw.length) {
    const amp = raw.indexOf("&", i);
    if (amp === -1) {
      out += raw.slice(i);
      break;
    }
    out += raw.slice(i, amp);
    const semi = raw.indexOf(";", amp + 1);
    if (semi === -1 || semi - amp > 16) {
      throw new MalImportError("invalid_xml", "Malformed XML entity reference.");
    }
    const ref = raw.slice(amp + 1, semi);
    if (ref === "amp") {
      out += "&";
    } else if (ref === "lt") {
      out += "<";
    } else if (ref === "gt") {
      out += ">";
    } else if (ref === "quot") {
      out += '"';
    } else if (ref === "apos") {
      out += "'";
    } else if (ref.length >= 2 && ref[0] === "#") {
      const isHex = ref[1] === "x" || ref[1] === "X";
      const digits = isHex ? ref.slice(2) : ref.slice(1);
      if (
        !digits ||
        (isHex ? !/^[0-9a-fA-F]+$/.test(digits) : !/^[0-9]+$/.test(digits))
      ) {
        throw new MalImportError("invalid_xml", "Invalid numeric character reference in XML.");
      }
      const cp = Number.parseInt(digits, isHex ? 16 : 10);
      if (!Number.isFinite(cp) || !isValidXmlCodePoint(cp)) {
        throw new MalImportError("unsafe_xml", "Disallowed character reference in XML.");
      }
      out += String.fromCodePoint(cp);
    } else {
      throw new MalImportError(
        "unsafe_xml",
        "Custom XML entities are not allowed in MAL import files.",
      );
    }
    i = semi + 1;
  }
  return out;
}

/**
 * Linearly validates that the XML contains no DTD (`<!DOCTYPE`), entity declarations
 * (`<!ENTITY`), or other unsafe declarations outside comments and CDATA sections, and
 * verifies balanced comment/CDATA/PI delimiters.
 */
function assertSafeXmlStructure(xml: string): void {
  const len = xml.length;
  let i = 0;
  while (i < len) {
    const lt = xml.indexOf("<", i);
    if (lt === -1) break;

    if (xml.startsWith("<!--", lt)) {
      const end = xml.indexOf("-->", lt + 4);
      if (end === -1) {
        throw new MalImportError("invalid_xml", "Unclosed XML comment.");
      }
      i = end + 3;
      continue;
    }

    if (xml.startsWith("<![CDATA[", lt)) {
      const end = xml.indexOf("]]>", lt + 9);
      if (end === -1) {
        throw new MalImportError("invalid_xml", "Unclosed CDATA section.");
      }
      i = end + 3;
      continue;
    }

    if (xml.startsWith("<?", lt)) {
      const end = xml.indexOf("?>", lt + 2);
      if (end === -1) {
        throw new MalImportError("invalid_xml", "Unclosed XML processing instruction.");
      }
      i = end + 2;
      continue;
    }

    if (xml.startsWith("<!", lt)) {
      const upperSlice = xml.slice(lt, lt + 16).toUpperCase();
      if (
        upperSlice.startsWith("<!DOCTYPE") ||
        upperSlice.startsWith("<!ENTITY") ||
        upperSlice.startsWith("<!ELEMENT") ||
        upperSlice.startsWith("<!ATTLIST") ||
        upperSlice.startsWith("<!NOTATION")
      ) {
        throw new MalImportError(
          "unsafe_xml",
          "XML DTD and entity declarations are not allowed.",
        );
      }
      throw new MalImportError("unsafe_xml", "Unsupported XML declaration.");
    }

    i = lt + 1;
  }
}

/** Reads an element's text content (supporting CDATA, comments, and standard entities). */
function parseSimpleElementValue(
  xml: string,
  startIdx: number,
  tagName: string,
): { value: string; nextIdx: number } {
  const len = xml.length;
  let i = startIdx;
  let value = "";
  const closeMarker = `</${tagName}`;

  while (i < len) {
    const lt = xml.indexOf("<", i);
    if (lt === -1) {
      throw new MalImportError("invalid_xml", `Unclosed <${tagName}> element.`);
    }
    if (lt > i) {
      value += decodeSafeXmlText(xml.slice(i, lt));
    }

    if (xml.startsWith("<![CDATA[", lt)) {
      const end = xml.indexOf("]]>", lt + 9);
      if (end === -1) {
        throw new MalImportError("invalid_xml", "Unclosed CDATA section.");
      }
      value += xml.slice(lt + 9, end);
      i = end + 3;
      continue;
    }

    if (xml.startsWith("<!--", lt)) {
      const end = xml.indexOf("-->", lt + 4);
      if (end === -1) {
        throw new MalImportError("invalid_xml", "Unclosed XML comment.");
      }
      i = end + 3;
      continue;
    }

    if (xml.startsWith(closeMarker, lt)) {
      let endTag = lt + closeMarker.length;
      while (endTag < len && isXmlWhitespace(xml.charCodeAt(endTag))) {
        endTag++;
      }
      if (endTag < len && xml[endTag] === ">") {
        return { value, nextIdx: endTag + 1 };
      }
    }

    throw new MalImportError("invalid_xml", `Unexpected nested markup inside <${tagName}>.`);
  }

  throw new MalImportError("invalid_xml", `Unclosed <${tagName}> element.`);
}

/** Skips an element body without decoding or retaining its text (used for PII/ignored fields). */
function skipSimpleElementValue(xml: string, startIdx: number, tagName: string): number {
  const len = xml.length;
  let i = startIdx;
  let depth = 1;

  while (i < len) {
    const lt = xml.indexOf("<", i);
    if (lt === -1) {
      throw new MalImportError("invalid_xml", `Unclosed <${tagName}> element.`);
    }
    if (xml.startsWith("<![CDATA[", lt)) {
      const end = xml.indexOf("]]>", lt + 9);
      if (end === -1) {
        throw new MalImportError("invalid_xml", "Unclosed CDATA section.");
      }
      i = end + 3;
      continue;
    }
    if (xml.startsWith("<!--", lt)) {
      const end = xml.indexOf("-->", lt + 4);
      if (end === -1) {
        throw new MalImportError("invalid_xml", "Unclosed XML comment.");
      }
      i = end + 3;
      continue;
    }
    const gt = findTagEnd(xml, lt);
    if (gt === -1) {
      throw new MalImportError("invalid_xml", "Malformed XML tag.");
    }
    if (xml.startsWith("</", lt)) {
      depth--;
      if (depth === 0) {
        const closeName = xml.slice(lt + 2, gt).trim();
        if (closeName !== tagName) {
          throw new MalImportError("invalid_xml", `Unexpected closing tag </${closeName}>.`);
        }
        return gt + 1;
      }
      i = gt + 1;
      continue;
    }
    const selfClosing = xml[gt - 1] === "/";
    if (!selfClosing) {
      depth++;
    }
    i = gt + 1;
  }

  throw new MalImportError("invalid_xml", `Unclosed <${tagName}> element.`);
}

function findTagEnd(xml: string, ltIdx: number): number {
  let quote = 0;
  for (let i = ltIdx + 1; i < xml.length; i++) {
    const ch = xml.charCodeAt(i);
    if (quote !== 0) {
      if (ch === quote) quote = 0;
      continue;
    }
    if (ch === 0x22 || ch === 0x27) {
      quote = ch;
    } else if (ch === 0x3e) {
      return i;
    } else if (ch === 0x3c) {
      return -1;
    }
  }
  return -1;
}

function readTagName(xml: string, startIdx: number, endIdx: number): string {
  let i = startIdx;
  while (i < endIdx) {
    const ch = xml.charCodeAt(i);
    if (isXmlWhitespace(ch) || ch === 0x2f || ch === 0x3e) break;
    i++;
  }
  return xml.slice(startIdx, i);
}

const KEPT_ANIME_TAGS = new Set([
  "series_animedb_id",
  "series_title",
  "series_type",
  "series_episodes",
  "my_watched_episodes",
  "my_status",
  "my_score",
]);

function parseFlatBlock(
  xml: string,
  startIdx: number,
  blockTag: string,
  keptTags: Set<string>,
): { fields: Record<string, string>; nextIdx: number } {
  const fields: Record<string, string> = {};
  const len = xml.length;
  let i = startIdx;

  while (i < len) {
    const lt = xml.indexOf("<", i);
    if (lt === -1) {
      throw new MalImportError("invalid_xml", `Unclosed <${blockTag}> block.`);
    }

    if (xml.startsWith("<!--", lt)) {
      const end = xml.indexOf("-->", lt + 4);
      if (end === -1) throw new MalImportError("invalid_xml", "Unclosed XML comment.");
      i = end + 3;
      continue;
    }

    if (xml.startsWith("</", lt)) {
      const gt = xml.indexOf(">", lt + 2);
      if (gt === -1) throw new MalImportError("invalid_xml", "Malformed closing tag.");
      const closeName = xml.slice(lt + 2, gt).trim();
      if (closeName !== blockTag) {
        throw new MalImportError("invalid_xml", `Unexpected closing tag </${closeName}>.`);
      }
      return { fields, nextIdx: gt + 1 };
    }

    const gt = findTagEnd(xml, lt);
    if (gt === -1) {
      throw new MalImportError("invalid_xml", "Malformed XML opening tag.");
    }
    const selfClosing = xml[gt - 1] === "/";
    const tagName = readTagName(xml, lt + 1, gt);
    if (!tagName) {
      throw new MalImportError("invalid_xml", "Empty XML tag name.");
    }

    if (selfClosing) {
      if (keptTags.has(tagName) && !Object.prototype.hasOwnProperty.call(fields, tagName)) {
        fields[tagName] = "";
      }
      i = gt + 1;
      continue;
    }

    if (keptTags.has(tagName)) {
      const parsed = parseSimpleElementValue(xml, gt + 1, tagName);
      fields[tagName] = parsed.value;
      i = parsed.nextIdx;
    } else {
      i = skipSimpleElementValue(xml, gt + 1, tagName);
    }
  }

  throw new MalImportError("invalid_xml", `Unclosed <${blockTag}> block.`);
}

export function normalizeMalStatus(raw: string): MalStatus {
  const clean = raw.trim().toLowerCase().replace(/[\s_-]+/g, " ");
  if (clean === "plan to watch" || clean === "plantowatch" || clean === "6") {
    return "plan_to_watch";
  }
  if (clean === "watching" || clean === "1") {
    return "watching";
  }
  if (clean === "completed" || clean === "2") {
    return "completed";
  }
  if (clean === "on hold" || clean === "onhold" || clean === "3") {
    return "on_hold";
  }
  if (clean === "dropped" || clean === "4") {
    return "dropped";
  }
  return "unknown";
}

function parsePositiveIntStrict(raw: string | undefined): number | null {
  const trimmed = (raw ?? "").trim();
  if (!/^\d+$/.test(trimmed)) return null;
  const num = Number.parseInt(trimmed, 10);
  if (!Number.isSafeInteger(num) || num <= 0) return null;
  return num;
}

function parseNonNegativeInt(raw: string | undefined): number {
  const trimmed = (raw ?? "").trim();
  if (!/^\d+$/.test(trimmed)) return 0;
  const num = Number.parseInt(trimmed, 10);
  if (!Number.isSafeInteger(num) || num < 0) return 0;
  return num;
}

function parseMalScore(raw: string | undefined): number | null {
  const trimmed = (raw ?? "").trim();
  if (!/^\d+$/.test(trimmed)) return null;
  const num = Number.parseInt(trimmed, 10);
  if (!Number.isSafeInteger(num) || num < 1 || num > 10) return null;
  return num;
}

function statusPriority(status: MalImportableStatus): number {
  if (status === "completed") return 3;
  if (status === "watching") return 2;
  return 1;
}

function shouldReplaceDuplicate(existing: MalAnimeEntry, incoming: MalAnimeEntry): boolean {
  const pDiff = statusPriority(incoming.status) - statusPriority(existing.status);
  if (pDiff !== 0) return pDiff > 0;
  if (incoming.watchedEpisodes !== existing.watchedEpisodes) {
    return incoming.watchedEpisodes > existing.watchedEpisodes;
  }
  return Boolean(!existing.title && incoming.title);
}

/**
 * Safely parses an official MyAnimeList anime export XML string.
 *
 * Security & privacy invariants:
 * - Rejects DTDs, `<!ENTITY>`, and custom entities.
 * - Rejects manga exports (`user_export_type=2` or `<manga>` blocks).
 * - Never extracts or stores `<user_name>`, `<user_id>`, `<my_comments>`, or `<my_tags>`.
 * - Deduplicates repeated `series_animedb_id` entries deterministically.
 */
export function parseMalAnimeXml(
  xml: string,
  options?: { maxXmlBytes?: number; maxEntries?: number },
): ParsedMalExport {
  const maxXmlBytes = options?.maxXmlBytes ?? MAX_MAL_XML_BYTES;
  const maxEntries = options?.maxEntries ?? MAX_MAL_ENTRIES;

  const cleanXml = xml.charCodeAt(0) === 0xfeff ? xml.slice(1) : xml;
  if (cleanXml.trim().length === 0) {
    throw new MalImportError("empty_file", "XML content is empty.");
  }
  if (cleanXml.length > maxXmlBytes) {
    throw new MalImportError(
      "file_too_large",
      `XML content exceeds the ${Math.round(maxXmlBytes / (1024 * 1024))} MB limit.`,
    );
  }

  assertSafeXmlStructure(cleanXml);

  const len = cleanXml.length;
  let i = 0;
  let foundRoot = false;
  let closedRoot = false;
  let hasMangaTag = false;
  let totalRawEntries = 0;
  let duplicateCount = 0;

  const skipped: MalSkippedEntry[] = [];
  const byMalId = new Map<number, MalAnimeEntry>();
  const insertionOrder: number[] = [];

  const MYINFO_TAGS = new Set(["user_export_type"]);

  // Advance to root <myanimelist>
  while (i < len) {
    const ch = cleanXml.charCodeAt(i);
    if (isXmlWhitespace(ch)) {
      i++;
      continue;
    }
    if (cleanXml.startsWith("<?", i)) {
      i = cleanXml.indexOf("?>", i + 2) + 2;
      continue;
    }
    if (cleanXml.startsWith("<!--", i)) {
      i = cleanXml.indexOf("-->", i + 4) + 3;
      continue;
    }
    if (cleanXml[i] !== "<") {
      throw new MalImportError("invalid_xml", "Expected XML root <myanimelist> element.");
    }
    const gt = findTagEnd(cleanXml, i);
    if (gt === -1) {
      throw new MalImportError("invalid_xml", "Malformed XML root tag.");
    }
    const rootName = readTagName(cleanXml, i + 1, gt);
    if (rootName !== "myanimelist") {
      throw new MalImportError(
        "invalid_xml",
        "Not an official MyAnimeList export (missing <myanimelist> root).",
      );
    }
    foundRoot = true;
    const selfClosingRoot = cleanXml[gt - 1] === "/";
    i = gt + 1;
    if (selfClosingRoot) {
      closedRoot = true;
    }
    break;
  }

  if (!foundRoot) {
    throw new MalImportError(
      "invalid_xml",
      "Not an official MyAnimeList export (missing <myanimelist> root).",
    );
  }

  while (!closedRoot && i < len) {
    const lt = cleanXml.indexOf("<", i);
    if (lt === -1) break;

    // Ensure only whitespace between top-level children inside <myanimelist>
    for (let w = i; w < lt; w++) {
      if (!isXmlWhitespace(cleanXml.charCodeAt(w))) {
        throw new MalImportError("invalid_xml", "Unexpected text outside MAL XML elements.");
      }
    }

    if (cleanXml.startsWith("<!--", lt)) {
      const end = cleanXml.indexOf("-->", lt + 4);
      if (end === -1) throw new MalImportError("invalid_xml", "Unclosed XML comment.");
      i = end + 3;
      continue;
    }

    if (cleanXml.startsWith("</", lt)) {
      const gt = cleanXml.indexOf(">", lt + 2);
      if (gt === -1) throw new MalImportError("invalid_xml", "Malformed closing tag.");
      const closeName = cleanXml.slice(lt + 2, gt).trim();
      if (closeName !== "myanimelist") {
        throw new MalImportError("invalid_xml", `Unexpected closing tag </${closeName}>.`);
      }
      closedRoot = true;
      i = gt + 1;
      break;
    }

    const gt = findTagEnd(cleanXml, lt);
    if (gt === -1) {
      throw new MalImportError("invalid_xml", "Malformed XML tag inside <myanimelist>.");
    }
    const selfClosing = cleanXml[gt - 1] === "/";
    const tagName = readTagName(cleanXml, lt + 1, gt);

    if (selfClosing) {
      if (tagName === "manga") hasMangaTag = true;
      i = gt + 1;
      continue;
    }

    if (tagName === "myinfo") {
      const block = parseFlatBlock(cleanXml, gt + 1, "myinfo", MYINFO_TAGS);
      const exportType = (block.fields.user_export_type ?? "").trim();
      if (exportType === "2") {
        throw new MalImportError(
          "manga_export",
          "This file is a MyAnimeList manga export. Please export your anime list instead.",
        );
      }
      i = block.nextIdx;
      continue;
    }

    if (tagName === "manga") {
      hasMangaTag = true;
      const block = parseFlatBlock(cleanXml, gt + 1, "manga", new Set<string>());
      i = block.nextIdx;
      continue;
    }

    if (tagName === "anime") {
      totalRawEntries++;
      if (totalRawEntries > maxEntries) {
        throw new MalImportError(
          "too_many_entries",
          `Export exceeds the maximum supported limit of ${maxEntries.toLocaleString()} anime entries.`,
        );
      }

      const block = parseFlatBlock(cleanXml, gt + 1, "anime", KEPT_ANIME_TAGS);
      i = block.nextIdx;

      const malId = parsePositiveIntStrict(block.fields.series_animedb_id);
      const title = (block.fields.series_title ?? "").trim();
      const rawStatus = (block.fields.my_status ?? "").trim();

      if (malId === null) {
        skipped.push({
          malId: null,
          title: title || "Untitled entry",
          rawStatus,
          reason: "invalid_id",
        });
        continue;
      }

      const status = normalizeMalStatus(rawStatus);
      if (status === "on_hold") {
        skipped.push({
          malId,
          title: title || `MAL #${malId}`,
          rawStatus: rawStatus || "On-Hold",
          reason: "status_on_hold",
        });
        continue;
      }
      if (status === "dropped") {
        skipped.push({
          malId,
          title: title || `MAL #${malId}`,
          rawStatus: rawStatus || "Dropped",
          reason: "status_dropped",
        });
        continue;
      }
      if (status === "unknown") {
        skipped.push({
          malId,
          title: title || `MAL #${malId}`,
          rawStatus: rawStatus || "Unknown",
          reason: "unsupported_status",
        });
        continue;
      }

      const totalEpisodes = parseNonNegativeInt(block.fields.series_episodes);
      const watchedEpisodes = parseNonNegativeInt(block.fields.my_watched_episodes);
      const entry: MalAnimeEntry = {
        malId,
        title: title || `MAL #${malId}`,
        seriesType: (block.fields.series_type ?? "").trim(),
        totalEpisodes,
        watchedEpisodes:
          status === "completed" && watchedEpisodes === 0 && totalEpisodes > 0
            ? totalEpisodes
            : watchedEpisodes,
        status,
        score: parseMalScore(block.fields.my_score),
      };

      const existing = byMalId.get(malId);
      if (existing) {
        duplicateCount++;
        skipped.push({
          malId,
          title: entry.title,
          rawStatus: rawStatus || status,
          reason: "duplicate_in_file",
        });
        if (shouldReplaceDuplicate(existing, entry)) {
          byMalId.set(malId, entry);
        }
      } else {
        byMalId.set(malId, entry);
        insertionOrder.push(malId);
      }
      continue;
    }

    // Ignore unknown top-level metadata blocks safely.
    const block = parseFlatBlock(cleanXml, gt + 1, tagName, new Set<string>());
    i = block.nextIdx;
  }

  if (!closedRoot) {
    throw new MalImportError("invalid_xml", "Truncated XML (missing </myanimelist> closing tag).");
  }

  if (hasMangaTag && totalRawEntries === 0) {
    throw new MalImportError(
      "manga_export",
      "This file is a MyAnimeList manga export. Please export your anime list instead.",
    );
  }

  const planToWatch: MalAnimeEntry[] = [];
  const watching: MalAnimeEntry[] = [];
  const completed: MalAnimeEntry[] = [];

  for (const malId of insertionOrder) {
    const entry = byMalId.get(malId);
    if (!entry) continue;
    if (entry.status === "plan_to_watch") {
      planToWatch.push(entry);
    } else if (entry.status === "watching") {
      watching.push(entry);
    } else {
      completed.push(entry);
    }
  }

  return {
    planToWatch,
    watching,
    completed,
    skipped,
    totalRawEntries,
    duplicateCount,
  };
}

// ---------------------------------------------------------------------------
// Preview calculation
// ---------------------------------------------------------------------------

export function getSelectedMalEntries(
  parsed: ParsedMalExport,
  selection: MalImportSelection,
): MalAnimeEntry[] {
  const out: MalAnimeEntry[] = [];
  if (selection.includePlanToWatch) out.push(...parsed.planToWatch);
  if (selection.includeWatching) out.push(...parsed.watching);
  if (selection.includeCompleted) out.push(...parsed.completed);
  return out;
}

export function buildMalImportPreview(
  parsed: ParsedMalExport,
  selection: MalImportSelection,
  existingLocalList: readonly ImportedMalEntry[] = [],
): MalImportPreview {
  const selected = getSelectedMalEntries(parsed, selection);
  const existingLocalMalIds = new Set(existingLocalList.map((e) => e.malId));

  let skippedOnHoldCount = 0;
  let skippedDroppedCount = 0;
  let skippedOtherCount = 0;

  for (const s of parsed.skipped) {
    if (s.reason === "status_on_hold") skippedOnHoldCount++;
    else if (s.reason === "status_dropped") skippedDroppedCount++;
    else if (s.reason !== "duplicate_in_file") skippedOtherCount++;
  }

  let alreadyInLocalListCount = 0;
  for (const entry of selected) {
    if (entry.status !== "plan_to_watch" && existingLocalMalIds.has(entry.malId)) {
      alreadyInLocalListCount++;
    }
  }

  return {
    planToWatchCount: parsed.planToWatch.length,
    watchingCount: parsed.watching.length,
    completedCount: parsed.completed.length,
    selectedCount: selected.length,
    duplicateCount: parsed.duplicateCount,
    skippedOnHoldCount,
    skippedDroppedCount,
    skippedOtherCount,
    totalSkippedCount: parsed.skipped.length,
    alreadyInLocalListCount,
    sampleEntries: selected.slice(0, 6),
  };
}

// ---------------------------------------------------------------------------
// Local imported list storage (Watching & Completed + episode counts, no PII)
// ---------------------------------------------------------------------------

function normalizeImportedEntry(raw: unknown): ImportedMalEntry | null {
  if (!raw || typeof raw !== "object") return null;
  const obj = raw as Record<string, unknown>;
  const malId = typeof obj.malId === "number" && Number.isSafeInteger(obj.malId) ? obj.malId : 0;
  const anilistId =
    typeof obj.anilistId === "number" && Number.isSafeInteger(obj.anilistId) ? obj.anilistId : 0;
  if (malId <= 0 || anilistId <= 0) return null;
  const status = obj.status === "watching" || obj.status === "completed" ? obj.status : null;
  if (!status) return null;
  const title = typeof obj.title === "string" && obj.title.trim() ? obj.title.trim() : `MAL #${malId}`;
  const watchedEpisodes =
    typeof obj.watchedEpisodes === "number" && Number.isFinite(obj.watchedEpisodes) && obj.watchedEpisodes >= 0
      ? Math.floor(obj.watchedEpisodes)
      : 0;
  const totalEpisodes =
    typeof obj.totalEpisodes === "number" && Number.isFinite(obj.totalEpisodes) && obj.totalEpisodes >= 0
      ? Math.floor(obj.totalEpisodes)
      : 0;
  const score =
    typeof obj.score === "number" && Number.isInteger(obj.score) && obj.score >= 1 && obj.score <= 10
      ? obj.score
      : null;
  const poster = typeof obj.poster === "string" ? obj.poster : "";
  const year = typeof obj.year === "string" ? obj.year : "";
  const format = typeof obj.format === "string" ? obj.format : "";
  const importedAt =
    typeof obj.importedAt === "number" && Number.isFinite(obj.importedAt) && obj.importedAt > 0
      ? obj.importedAt
      : 0;

  return {
    malId,
    anilistId,
    title,
    status,
    watchedEpisodes,
    totalEpisodes,
    score,
    poster,
    year,
    format,
    importedAt,
  };
}

export function readLocalMalImportedList(storage?: MalStorageLike | null): ImportedMalEntry[] {
  const store = storage ?? getRuntime().localStorage;
  if (!store) return [];
  try {
    const raw = store.getItem(MAL_IMPORTED_LIST_STORAGE_KEY);
    if (!raw) return [];
    const parsed: unknown = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];
    const byMalId = new Map<number, ImportedMalEntry>();
    for (const item of parsed) {
      const normalized = normalizeImportedEntry(item);
      if (normalized) {
        byMalId.set(normalized.malId, normalized);
      }
    }
    return Array.from(byMalId.values());
  } catch {
    return [];
  }
}

export function writeLocalMalImportedList(
  entries: readonly ImportedMalEntry[],
  storage?: MalStorageLike | null,
): void {
  const store = storage ?? getRuntime().localStorage;
  if (!store) return;
  try {
    store.setItem(MAL_IMPORTED_LIST_STORAGE_KEY, JSON.stringify(entries));
  } catch {
    // ignore storage quota/privacy failures
  }
}

/**
 * Merges incoming Watching/Completed MAL entries into an existing local imported list,
 * deduplicating by `malId` and `anilistId` while preserving unrelated previously imported items.
 */
export function mergeLocalMalImportedList(
  existing: readonly ImportedMalEntry[],
  incoming: readonly ImportedMalEntry[],
): ImportedMalEntry[] {
  const byMalId = new Map<number, ImportedMalEntry>();
  const malIdByAnilistId = new Map<number, number>();

  for (const item of existing) {
    byMalId.set(item.malId, item);
    malIdByAnilistId.set(item.anilistId, item.malId);
  }

  for (const item of incoming) {
    const existingMalForAnilist = malIdByAnilistId.get(item.anilistId);
    if (existingMalForAnilist !== undefined && existingMalForAnilist !== item.malId) {
      byMalId.delete(existingMalForAnilist);
    }
    byMalId.set(item.malId, item);
    malIdByAnilistId.set(item.anilistId, item.malId);
  }

  return Array.from(byMalId.values()).sort((a, b) => {
    if (a.status !== b.status) return a.status === "watching" ? -1 : 1;
    if (b.importedAt !== a.importedAt) return b.importedAt - a.importedAt;
    return a.title.localeCompare(b.title);
  });
}

export function removeLocalMalImportedEntry(
  malId: number,
  storage?: MalStorageLike | null,
): ImportedMalEntry[] {
  const next = readLocalMalImportedList(storage).filter((e) => e.malId !== malId);
  writeLocalMalImportedList(next, storage);
  return next;
}

export function clearLocalMalImportedList(storage?: MalStorageLike | null): void {
  const store = storage ?? getRuntime().localStorage;
  if (!store) return;
  try {
    if (typeof store.removeItem === "function") {
      store.removeItem(MAL_IMPORTED_LIST_STORAGE_KEY);
    } else {
      store.setItem(MAL_IMPORTED_LIST_STORAGE_KEY, "[]");
    }
  } catch {
    // ignore storage failures
  }
}

// ---------------------------------------------------------------------------
// Rate-limited batch AniList `idMal_in` mapping
// ---------------------------------------------------------------------------

export type SleepFn = (ms: number, signal?: MalAbortSignalLike) => Promise<void>;

export function defaultAbortableSleep(ms: number, signal?: MalAbortSignalLike): Promise<void> {
  if (ms <= 0 || signal?.aborted) {
    return Promise.resolve();
  }
  const runtime = getRuntime();
  if (typeof runtime.setTimeout !== "function") {
    return Promise.resolve();
  }
  return new Promise((resolve) => {
    let settled = false;
    const finish = () => {
      if (settled) return;
      settled = true;
      if (signal?.removeEventListener) {
        signal.removeEventListener("abort", onAbort);
      }
      resolve();
    };
    const onAbort = () => {
      if (typeof runtime.clearTimeout === "function") {
        runtime.clearTimeout(timer);
      }
      finish();
    };
    const timer = runtime.setTimeout!(finish, ms);
    if (signal?.addEventListener) {
      signal.addEventListener("abort", onAbort, { once: true });
    }
  });
}

export interface BatchMapMalOptions {
  batchSize?: number;
  minBatchDelayMs?: number;
  maxRetries?: number;
  signal?: MalAbortSignalLike;
  sleep?: SleepFn;
  onProgress?: (progress: MalImportProgress) => void;
}

export interface BatchMapMalResult {
  matched: Map<number, MalMappedAnime>;
  notFoundIds: Set<number>;
  failedReasons: Map<number, "rate_limited" | "network_error">;
  cancelled: boolean;
}

export async function batchMapMalIdsToAniList(
  malIds: readonly number[],
  mapBatch: (ids: number[]) => Promise<MalBatchMapResponse>,
  options?: BatchMapMalOptions,
): Promise<BatchMapMalResult> {
  const batchSize = Math.max(1, Math.min(MAL_BATCH_SIZE, options?.batchSize ?? MAL_BATCH_SIZE));
  const minBatchDelayMs = Math.max(0, options?.minBatchDelayMs ?? DEFAULT_MAL_BATCH_DELAY_MS);
  const maxRetries = Math.max(0, Math.min(4, options?.maxRetries ?? 2));
  const sleep = options?.sleep ?? defaultAbortableSleep;
  const signal = options?.signal;

  const uniqueIds: number[] = [];
  const seen = new Set<number>();
  for (const id of malIds) {
    if (Number.isSafeInteger(id) && id > 0 && !seen.has(id)) {
      seen.add(id);
      uniqueIds.push(id);
    }
  }

  const matched = new Map<number, MalMappedAnime>();
  const notFoundIds = new Set<number>();
  const failedReasons = new Map<number, "rate_limited" | "network_error">();

  if (uniqueIds.length === 0) {
    return { matched, notFoundIds, failedReasons, cancelled: false };
  }

  const batches: number[][] = [];
  for (let offset = 0; offset < uniqueIds.length; offset += batchSize) {
    batches.push(uniqueIds.slice(offset, offset + batchSize));
  }

  let lastRemaining: number | null = null;
  let processed = 0;
  let cancelled = false;

  for (let batchIdx = 0; batchIdx < batches.length; batchIdx++) {
    if (signal?.aborted) {
      cancelled = true;
      break;
    }

    if (batchIdx > 0) {
      const delayMs =
        lastRemaining !== null && lastRemaining <= 2
          ? Math.max(minBatchDelayMs, 2500)
          : minBatchDelayMs;
      if (delayMs > 0) {
        await sleep(delayMs, signal);
        if (signal?.aborted) {
          cancelled = true;
          break;
        }
      }
    }

    const batch = batches[batchIdx];
    options?.onProgress?.({
      phase: "mapping",
      completedBatches: batchIdx,
      totalBatches: batches.length,
      processedEntries: processed,
      totalEntries: uniqueIds.length,
      matchedCount: matched.size,
    });

    let completed = false;
    let lastFailure: "rate_limited" | "network_error" = "network_error";

    for (let attempt = 0; attempt <= maxRetries; attempt++) {
      if (signal?.aborted) {
        cancelled = true;
        break;
      }

      try {
        const resp = await mapBatch(batch);
        if (resp.rateLimited) {
          lastFailure = "rate_limited";
          lastRemaining = 0;
          if (attempt < maxRetries) {
            const rawWait = resp.retryAfterSec ?? 5 * (attempt + 1);
            const waitSec = Math.max(1, Math.min(65, Math.ceil(rawWait)));
            options?.onProgress?.({
              phase: "rate_limit_wait",
              completedBatches: batchIdx,
              totalBatches: batches.length,
              processedEntries: processed,
              totalEntries: uniqueIds.length,
              matchedCount: matched.size,
              waitSeconds: waitSec,
            });
            await sleep(waitSec * 1000, signal);
            continue;
          }
          break;
        }

        lastRemaining =
          typeof resp.rateLimitRemaining === "number" ? resp.rateLimitRemaining : null;

        const batchFound = new Set<number>();
        for (const item of resp.matched) {
          if (item.malId > 0 && item.anilistId > 0) {
            matched.set(item.malId, item);
            batchFound.add(item.malId);
          }
        }
        for (const id of batch) {
          if (!batchFound.has(id)) {
            notFoundIds.add(id);
          }
        }
        completed = true;
        break;
      } catch {
        lastFailure = "network_error";
        if (signal?.aborted) {
          cancelled = true;
          break;
        }
        if (attempt < maxRetries) {
          await sleep(1000 * (attempt + 1), signal);
          continue;
        }
      }
    }

    if (cancelled) break;

    if (!completed) {
      for (const id of batch) {
        failedReasons.set(id, lastFailure);
      }
    }

    processed += batch.length;
    options?.onProgress?.({
      phase: "mapping",
      completedBatches: batchIdx + 1,
      totalBatches: batches.length,
      processedEntries: processed,
      totalEntries: uniqueIds.length,
      matchedCount: matched.size,
    });
  }

  return { matched, notFoundIds, failedReasons, cancelled };
}

// ---------------------------------------------------------------------------
// Full import & retry orchestrator
// ---------------------------------------------------------------------------

export interface ExecuteMalImportDeps {
  getWatchlist: () => Promise<WatchlistItem[]>;
  addWatchlist: (item: WatchlistItem) => Promise<boolean>;
  mapMalIds: (malIds: number[]) => Promise<MalBatchMapResponse>;
  storage?: MalStorageLike | null;
  nowSec?: () => number;
  signal?: MalAbortSignalLike;
  sleep?: SleepFn;
  batchSize?: number;
  minBatchDelayMs?: number;
  maxRetries?: number;
  onProgress?: (progress: MalImportProgress) => void;
}

/**
 * Executes a confirmed MAL import (or a retry of unmatched/failed entries).
 *
 * Guarantees:
 * - Existing watch history (`watch_progress`) is NEVER modified or deleted.
 * - Existing bookmarks (`watchlist`) are NEVER removed or overwritten; `Plan to Watch`
 *   only adds non-duplicate anime bookmarks.
 * - `Watching` and `Completed` entries (with episode counts) are merged into the local
 *   imported list without duplicating previously saved entries.
 * - Failed / unmatched entries are returned cleanly so the user can retry only those items.
 */
export async function executeMalImport(
  entries: readonly MalAnimeEntry[],
  deps: ExecuteMalImportDeps,
  priorSkipped: readonly MalSkippedEntry[] = [],
): Promise<MalImportResult> {
  const skipped: MalSkippedEntry[] = [...priorSkipped];
  const unmatched: MalUnmatchedEntry[] = [];

  if (entries.length === 0) {
    return {
      bookmarksAdded: 0,
      bookmarksAlreadyPresent: 0,
      watchingSaved: 0,
      completedSaved: 0,
      dedupedCount: 0,
      skipped,
      unmatched,
      cancelled: false,
    };
  }

  // Deduplicate incoming entries by malId before mapping.
  const dedupedEntries: MalAnimeEntry[] = [];
  const seenMalIds = new Set<number>();
  let dedupedCount = 0;

  for (const entry of entries) {
    if (seenMalIds.has(entry.malId)) {
      dedupedCount++;
      skipped.push({
        malId: entry.malId,
        title: entry.title,
        rawStatus: entry.status,
        reason: "duplicate_in_file",
      });
      continue;
    }
    seenMalIds.add(entry.malId);
    dedupedEntries.push(entry);
  }

  // Read existing anime bookmarks first so we never toggle off an existing bookmark.
  const existingWatchlist = await deps.getWatchlist();
  const existingAnimeBookmarks = new Set<string>();
  for (const item of existingWatchlist) {
    if (item.ott === "anime") {
      existingAnimeBookmarks.add(item.titleId);
    }
  }

  const mapping = await batchMapMalIdsToAniList(
    dedupedEntries.map((e) => e.malId),
    deps.mapMalIds,
    {
      batchSize: deps.batchSize,
      minBatchDelayMs: deps.minBatchDelayMs,
      maxRetries: deps.maxRetries,
      signal: deps.signal,
      sleep: deps.sleep,
      onProgress: deps.onProgress,
    },
  );

  deps.onProgress?.({
    phase: "saving",
    completedBatches: 1,
    totalBatches: 1,
    processedEntries: dedupedEntries.length,
    totalEntries: dedupedEntries.length,
    matchedCount: mapping.matched.size,
  });

  const now = deps.nowSec ? deps.nowSec() : Math.floor(Date.now() / 1000);
  const seenAnilistPlan = new Set<number>();
  const seenAnilistLocal = new Set<number>();

  let bookmarksAdded = 0;
  let bookmarksAlreadyPresent = 0;
  let watchingSaved = 0;
  let completedSaved = 0;
  const incomingLocalEntries: ImportedMalEntry[] = [];

  for (const entry of dedupedEntries) {
    const mapped = mapping.matched.get(entry.malId);
    if (!mapped) {
      const failReason = mapping.failedReasons.get(entry.malId);
      const reason: MalUnmatchedReason =
        failReason ??
        (mapping.notFoundIds.has(entry.malId)
          ? "not_found_on_anilist"
          : mapping.cancelled
            ? "cancelled"
            : "network_error");
      unmatched.push({ entry, reason });
      continue;
    }

    if (entry.status === "plan_to_watch") {
      if (seenAnilistPlan.has(mapped.anilistId)) {
        dedupedCount++;
        skipped.push({
          malId: entry.malId,
          title: entry.title,
          rawStatus: "Plan to Watch",
          reason: "duplicate_anilist_mapping",
        });
        continue;
      }
      seenAnilistPlan.add(mapped.anilistId);

      const titleId = String(mapped.anilistId);
      if (existingAnimeBookmarks.has(titleId)) {
        bookmarksAlreadyPresent++;
        dedupedCount++;
        continue;
      }

      const bookmarkItem: WatchlistItem = {
        ott: "anime",
        titleId,
        kind: "series",
        title: mapped.title || entry.title,
        year: mapped.year,
        poster: mapped.poster,
        backdrop: mapped.backdrop || mapped.poster,
        addedAt: now,
      };

      try {
        const added = await deps.addWatchlist(bookmarkItem);
        existingAnimeBookmarks.add(titleId);
        if (added) bookmarksAdded++;
        else bookmarksAlreadyPresent++;
      } catch {
        unmatched.push({ entry, reason: "bookmark_save_failed" });
      }
      continue;
    }

    // Watching or Completed → local imported list with status + episode counts
    if (seenAnilistLocal.has(mapped.anilistId)) {
      dedupedCount++;
      skipped.push({
        malId: entry.malId,
        title: entry.title,
        rawStatus: entry.status === "watching" ? "Watching" : "Completed",
        reason: "duplicate_anilist_mapping",
      });
      continue;
    }
    seenAnilistLocal.add(mapped.anilistId);

    const totalEpisodes =
      entry.totalEpisodes > 0
        ? entry.totalEpisodes
        : typeof mapped.episodes === "number" && mapped.episodes > 0
          ? mapped.episodes
          : 0;
    const watchedEpisodes =
      entry.status === "completed" && entry.watchedEpisodes === 0 && totalEpisodes > 0
        ? totalEpisodes
        : entry.watchedEpisodes;

    incomingLocalEntries.push({
      malId: entry.malId,
      anilistId: mapped.anilistId,
      title: mapped.title || entry.title,
      status: entry.status,
      watchedEpisodes,
      totalEpisodes,
      score: entry.score,
      poster: mapped.poster,
      year: mapped.year,
      format: mapped.format || entry.seriesType,
      importedAt: now,
    });

    if (entry.status === "watching") {
      watchingSaved++;
    } else {
      completedSaved++;
    }
  }

  if (incomingLocalEntries.length > 0) {
    const existingLocal = readLocalMalImportedList(deps.storage);
    const merged = mergeLocalMalImportedList(existingLocal, incomingLocalEntries);
    writeLocalMalImportedList(merged, deps.storage);
  }

  return {
    bookmarksAdded,
    bookmarksAlreadyPresent,
    watchingSaved,
    completedSaved,
    dedupedCount,
    skipped,
    unmatched,
    cancelled: mapping.cancelled,
  };
}

// ---------------------------------------------------------------------------
// Formatting helpers
// ---------------------------------------------------------------------------

export function formatMalEpisodeCount(watched: number, total: number): string {
  const safeWatched = Math.max(0, Math.floor(watched));
  const safeTotal = Math.max(0, Math.floor(total));
  if (safeTotal > 0) {
    return `${safeWatched} / ${safeTotal} ep${safeTotal === 1 ? "" : "s"}`;
  }
  return `${safeWatched} ep${safeWatched === 1 ? "" : "s"}`;
}

export function formatMalSkipReason(reason: MalSkipReason): string {
  switch (reason) {
    case "status_on_hold":
      return "On-Hold";
    case "status_dropped":
      return "Dropped";
    case "duplicate_in_file":
      return "Duplicate in file";
    case "duplicate_anilist_mapping":
      return "Duplicate AniList title";
    case "invalid_id":
      return "Invalid MAL ID";
    default:
      return "Unsupported status";
  }
}

export function formatMalUnmatchedReason(reason: MalUnmatchedReason): string {
  switch (reason) {
    case "not_found_on_anilist":
      return "No AniList match";
    case "rate_limited":
      return "AniList rate limit";
    case "bookmark_save_failed":
      return "Could not save bookmark";
    case "cancelled":
      return "Cancelled before mapping";
    default:
      return "Network error";
  }
}
