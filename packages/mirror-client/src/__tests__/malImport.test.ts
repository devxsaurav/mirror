import { describe, expect, it, vi } from "vitest";
import {
  batchMapMalIdsToAniList,
  buildMalImportPreview,
  clearLocalMalImportedList,
  executeMalImport,
  MalImportError,
  MAX_MAL_COMPRESSED_BYTES,
  MAX_MAL_XML_BYTES,
  parseMalAnimeXml,
  readLocalMalImportedList,
  readMalImportBytes,
  readMalImportFile,
  removeLocalMalImportedEntry,
  type MalStorageLike,
} from "../malImport.ts";
import type { MalBatchMapResponse, WatchlistItem } from "../types.ts";

function asciiBytes(text: string): Uint8Array {
  const out = new Uint8Array(text.length);
  for (let i = 0; i < text.length; i++) {
    out[i] = text.charCodeAt(i) & 0xff;
  }
  return out;
}

function makeMemoryStorage(): MalStorageLike & { dump(): Record<string, string> } {
  const map = new Map<string, string>();
  return {
    getItem: (k) => map.get(k) ?? null,
    setItem: (k, v) => {
      map.set(k, v);
    },
    removeItem: (k) => {
      map.delete(k);
    },
    dump: () => Object.fromEntries(map.entries()),
  };
}

const SAMPLE_MAL_XML = `<?xml version="1.0" encoding="UTF-8"?>
<!-- Created by XML Export feature at MyAnimeList.net -->
<myanimelist>
  <myinfo>
    <user_id>987654</user_id>
    <user_name>secret_private_user</user_name>
    <user_export_type>1</user_export_type>
  </myinfo>
  <anime>
    <series_animedb_id>1</series_animedb_id>
    <series_title><![CDATA[Cowboy Bebop]]></series_title>
    <series_type>TV</series_type>
    <series_episodes>26</series_episodes>
    <my_watched_episodes>0</my_watched_episodes>
    <my_score>0</my_score>
    <my_status>Plan to Watch</my_status>
    <my_comments><![CDATA[private personal note]]></my_comments>
    <my_tags><![CDATA[private-tag]]></my_tags>
  </anime>
  <anime>
    <series_animedb_id>5114</series_animedb_id>
    <series_title>Fullmetal Alchemist: Brotherhood &amp; Friends</series_title>
    <series_type>TV</series_type>
    <series_episodes>64</series_episodes>
    <my_watched_episodes>19</my_watched_episodes>
    <my_score>9</my_score>
    <my_status>Watching</my_status>
  </anime>
  <anime>
    <series_animedb_id>9253</series_animedb_id>
    <series_title><![CDATA[Steins;Gate]]></series_title>
    <series_type>TV</series_type>
    <series_episodes>24</series_episodes>
    <my_watched_episodes>24</my_watched_episodes>
    <my_score>10</my_score>
    <my_status>Completed</my_status>
  </anime>
  <anime>
    <series_animedb_id>5114</series_animedb_id>
    <series_title><![CDATA[Fullmetal Alchemist: Brotherhood]]></series_title>
    <series_type>TV</series_type>
    <series_episodes>64</series_episodes>
    <my_watched_episodes>5</my_watched_episodes>
    <my_status>Plan to Watch</my_status>
  </anime>
  <anime>
    <series_animedb_id>21</series_animedb_id>
    <series_title><![CDATA[One Piece]]></series_title>
    <series_type>TV</series_type>
    <series_episodes>0</series_episodes>
    <my_watched_episodes>100</my_watched_episodes>
    <my_status>On-Hold</my_status>
  </anime>
  <anime>
    <series_animedb_id>20</series_animedb_id>
    <series_title><![CDATA[Naruto]]></series_title>
    <series_type>TV</series_type>
    <series_episodes>220</series_episodes>
    <my_watched_episodes>12</my_watched_episodes>
    <my_status>Dropped</my_status>
  </anime>
  <anime>
    <series_animedb_id>invalid</series_animedb_id>
    <series_title><![CDATA[Broken Entry]]></series_title>
    <my_status>Plan to Watch</my_status>
  </anime>
</myanimelist>`;

describe("MAL XML/XML.gz import", () => {
  it("parses official MAL anime XML, deduplicates in-file entries, classifies skipped, and strips PII", () => {
    const parsed = parseMalAnimeXml(SAMPLE_MAL_XML);

    expect(parsed.totalRawEntries).toBe(7);
    expect(parsed.duplicateCount).toBe(1);
    expect(parsed.planToWatch).toEqual([
      {
        malId: 1,
        title: "Cowboy Bebop",
        seriesType: "TV",
        totalEpisodes: 26,
        watchedEpisodes: 0,
        status: "plan_to_watch",
        score: null,
      },
    ]);
    // Duplicate MAL #5114 keeps higher-priority Watching (19 eps) over Plan to Watch (5 eps)
    expect(parsed.watching).toEqual([
      {
        malId: 5114,
        title: "Fullmetal Alchemist: Brotherhood & Friends",
        seriesType: "TV",
        totalEpisodes: 64,
        watchedEpisodes: 19,
        status: "watching",
        score: 9,
      },
    ]);
    expect(parsed.completed).toEqual([
      {
        malId: 9253,
        title: "Steins;Gate",
        seriesType: "TV",
        totalEpisodes: 24,
        watchedEpisodes: 24,
        status: "completed",
        score: 10,
      },
    ]);

    expect(parsed.skipped.map((s) => s.reason)).toEqual([
      "duplicate_in_file",
      "status_on_hold",
      "status_dropped",
      "invalid_id",
    ]);

    // Verify no personal data (user_id, user_name, my_comments, my_tags) leaks into parsed result
    const serialized = JSON.stringify(parsed);
    expect(serialized).not.toContain("secret_private_user");
    expect(serialized).not.toContain("987654");
    expect(serialized).not.toContain("private personal note");
    expect(serialized).not.toContain("private-tag");

    const preview = buildMalImportPreview(parsed, {
      includePlanToWatch: true,
      includeWatching: true,
      includeCompleted: false,
    });
    expect(preview.selectedCount).toBe(2);
    expect(preview.skippedOnHoldCount).toBe(1);
    expect(preview.skippedDroppedCount).toBe(1);
    expect(preview.duplicateCount).toBe(1);
    expect(preview.skippedOtherCount).toBe(1);
  });

  it("rejects DTDs, ENTITY declarations, custom entities, and manga exports", () => {
    const withDoctype = `<?xml version="1.0"?>
      <!DOCTYPE myanimelist [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
      <myanimelist><anime><series_animedb_id>1</series_animedb_id><my_status>Watching</my_status></anime></myanimelist>`;
    expect(() => parseMalAnimeXml(withDoctype)).toThrowError(MalImportError);
    try {
      parseMalAnimeXml(withDoctype);
    } catch (e) {
      expect((e as MalImportError).code).toBe("unsafe_xml");
    }

    const withCustomEntity = `<myanimelist>
      <anime>
        <series_animedb_id>1</series_animedb_id>
        <series_title>&secret;</series_title>
        <my_status>Plan to Watch</my_status>
      </anime>
    </myanimelist>`;
    expect(() => parseMalAnimeXml(withCustomEntity)).toThrowError(MalImportError);

    const mangaExport = `<myanimelist>
      <myinfo><user_export_type>2</user_export_type></myinfo>
      <manga><manga_mangadb_id>1</manga_mangadb_id></manga>
    </myanimelist>`;
    try {
      parseMalAnimeXml(mangaExport);
      expect.unreachable("should reject manga export");
    } catch (e) {
      expect((e as MalImportError).code).toBe("manga_export");
    }
  });

  it("validates compressed/uncompressed file sizes and supports .xml.gz decompression", async () => {
    await expect(
      readMalImportFile({
        name: "huge.xml",
        size: MAX_MAL_XML_BYTES + 1,
        arrayBuffer: async () => new ArrayBuffer(0),
      }),
    ).rejects.toMatchObject({ code: "file_too_large" });

    await expect(
      readMalImportFile({
        name: "huge.xml.gz",
        size: MAX_MAL_COMPRESSED_BYTES + 1,
        arrayBuffer: async () => new ArrayBuffer(0),
      }),
    ).rejects.toMatchObject({ code: "file_too_large" });

    // Invalid gzip header for .gz file
    await expect(
      readMalImportBytes(asciiBytes("not-gzip"), "animelist.xml.gz"),
    ).rejects.toMatchObject({ code: "invalid_gzip" });

    // Valid gzip header routed through bounded decompressor
    const fakeGzip = new Uint8Array([0x1f, 0x8b, 0x08, 0x00]);
    const xmlOut = await readMalImportBytes(fakeGzip, "animelist.xml.gz", {
      decompressGzip: async (_bytes, maxBytes) => {
        expect(maxBytes).toBe(MAX_MAL_XML_BYTES);
        return asciiBytes(
          `<myanimelist><anime><series_animedb_id>1</series_animedb_id><series_title>Bebop</series_title><my_status>Plan to Watch</my_status></anime></myanimelist>`,
        );
      },
    });
    const parsed = parseMalAnimeXml(xmlOut);
    expect(parsed.planToWatch).toHaveLength(1);
    expect(parsed.planToWatch[0].malId).toBe(1);
  });

  it("batch maps AniList idMal_in with rate-limit Retry-After handling and polite pacing", async () => {
    const sleepCalls: number[] = [];
    let batch1Calls = 0;

    const mapBatch = vi.fn(async (ids: number[]): Promise<MalBatchMapResponse> => {
      if (ids[0] === 1) {
        batch1Calls++;
        if (batch1Calls === 1) {
          return {
            matched: [],
            rateLimited: true,
            retryAfterSec: 12,
            rateLimitRemaining: 0,
          };
        }
        return {
          matched: ids.map((id) => ({
            malId: id,
            anilistId: id + 1000,
            title: `Anime ${id}`,
            year: "2020",
            poster: `https://cdn.example/${id}.jpg`,
            backdrop: "",
            episodes: 12,
            format: "TV",
          })),
          rateLimited: false,
          retryAfterSec: null,
          rateLimitRemaining: 2, // low remaining triggers cautious delay before next batch
        };
      }

      // Second batch returns 1 match and 1 unmatched
      return {
        matched: [
          {
            malId: ids[0],
            anilistId: ids[0] + 1000,
            title: `Anime ${ids[0]}`,
            year: "2021",
            poster: "",
            backdrop: "",
            episodes: 24,
            format: "TV",
          },
        ],
        rateLimited: false,
        retryAfterSec: null,
        rateLimitRemaining: 25,
      };
    });

    const result = await batchMapMalIdsToAniList([1, 2, 3, 4], mapBatch, {
      batchSize: 2,
      minBatchDelayMs: 500,
      maxRetries: 2,
      sleep: async (ms) => {
        sleepCalls.push(ms);
      },
    });

    expect(result.cancelled).toBe(false);
    expect(result.matched.size).toBe(3);
    expect(result.notFoundIds.has(4)).toBe(true);
    expect(result.failedReasons.size).toBe(0);
    // First sleep: 12s Retry-After; second sleep: 2500ms cautious pacing because remaining <= 2
    expect(sleepCalls).toEqual([12_000, 2500]);
  });

  it("imports Plan to Watch to bookmarks without touching existing bookmarks, saves Watching/Completed locally, and retries unmatched cleanly", async () => {
    const storage = makeMemoryStorage();
    const existingBookmarks: WatchlistItem[] = [
      {
        ott: "anime",
        titleId: "1001", // Existing bookmark for MAL #1 — must be preserved, never toggled off!
        kind: "series",
        title: "Cowboy Bebop",
        year: "1998",
        poster: "",
        backdrop: "",
        addedAt: 100,
      },
    ];
    const toggleCalls: WatchlistItem[] = [];

    const parsed = parseMalAnimeXml(`<myanimelist>
      <anime><series_animedb_id>1</series_animedb_id><series_title>Cowboy Bebop</series_title><my_status>Plan to Watch</my_status></anime>
      <anime><series_animedb_id>2</series_animedb_id><series_title>Frieren</series_title><my_status>Plan to Watch</my_status></anime>
      <anime><series_animedb_id>3</series_animedb_id><series_title>Pluto</series_title><series_episodes>8</series_episodes><my_watched_episodes>3</my_watched_episodes><my_status>Watching</my_status></anime>
      <anime><series_animedb_id>4</series_animedb_id><series_title>Monster</series_title><series_episodes>74</series_episodes><my_watched_episodes>74</my_watched_episodes><my_score>10</my_score><my_status>Completed</my_status></anime>
      <anime><series_animedb_id>5</series_animedb_id><series_title>Missing Now</series_title><my_status>Plan to Watch</my_status></anime>
    </myanimelist>`);

    const allSelected = [...parsed.planToWatch, ...parsed.watching, ...parsed.completed];

    const firstRun = await executeMalImport(allSelected, {
      getWatchlist: async () => [...existingBookmarks],
      addWatchlist: async (item) => {
        toggleCalls.push(item);
        existingBookmarks.push(item);
        return true;
      },
      mapMalIds: async () => ({
        matched: [
          { malId: 1, anilistId: 1001, title: "Cowboy Bebop", year: "1998", poster: "", backdrop: "", episodes: 26, format: "TV" },
          { malId: 2, anilistId: 1002, title: "Frieren", year: "2023", poster: "p2", backdrop: "b2", episodes: 28, format: "TV" },
          { malId: 3, anilistId: 1003, title: "Pluto", year: "2023", poster: "p3", backdrop: "", episodes: 8, format: "ONA" },
          { malId: 4, anilistId: 1004, title: "Monster", year: "2004", poster: "p4", backdrop: "", episodes: 74, format: "TV" },
        ],
        rateLimited: false,
        retryAfterSec: null,
        rateLimitRemaining: 28,
      }),
      storage,
      nowSec: () => 500,
      minBatchDelayMs: 0,
    });

    // Existing bookmark (1001) preserved and NOT toggled! Only new bookmark (1002) added.
    expect(firstRun.bookmarksAdded).toBe(1);
    expect(firstRun.bookmarksAlreadyPresent).toBe(1);
    expect(toggleCalls.map((c) => c.titleId)).toEqual(["1002"]);
    expect(existingBookmarks.find((b) => b.titleId === "1001")?.addedAt).toBe(100);

    // Watching & Completed persisted locally with episode counts
    expect(firstRun.watchingSaved).toBe(1);
    expect(firstRun.completedSaved).toBe(1);
    const savedLocal = readLocalMalImportedList(storage);
    expect(savedLocal).toHaveLength(2);
    expect(savedLocal.find((e) => e.malId === 3)).toMatchObject({
      status: "watching",
      watchedEpisodes: 3,
      totalEpisodes: 8,
    });
    expect(savedLocal.find((e) => e.malId === 4)).toMatchObject({
      status: "completed",
      watchedEpisodes: 74,
      totalEpisodes: 74,
      score: 10,
    });

    // MAL #5 reported as unmatched & retryable
    expect(firstRun.unmatched).toHaveLength(1);
    expect(firstRun.unmatched[0].entry.malId).toBe(5);
    expect(firstRun.unmatched[0].reason).toBe("not_found_on_anilist");

    // Retry ONLY unmatched entry
    const retryMap = vi.fn(async (ids: number[]): Promise<MalBatchMapResponse> => {
      expect(ids).toEqual([5]);
      return {
        matched: [
          { malId: 5, anilistId: 1005, title: "Found On Retry", year: "2024", poster: "", backdrop: "", episodes: 12, format: "TV" },
        ],
        rateLimited: false,
        retryAfterSec: null,
        rateLimitRemaining: 27,
      };
    });

    const retryRun = await executeMalImport(
      firstRun.unmatched.map((u) => u.entry),
      {
        getWatchlist: async () => [...existingBookmarks],
        addWatchlist: async (item) => {
          toggleCalls.push(item);
          existingBookmarks.push(item);
          return true;
        },
        mapMalIds: retryMap,
        storage,
        nowSec: () => 600,
        minBatchDelayMs: 0,
      },
    );

    expect(retryRun.bookmarksAdded).toBe(1);
    expect(retryRun.unmatched).toHaveLength(0);
    expect(toggleCalls.map((c) => c.titleId)).toEqual(["1002", "1005"]);

    // Local list remove & clear helpers work cleanly
    const afterRemove = removeLocalMalImportedEntry(3, storage);
    expect(afterRemove).toHaveLength(1);
    clearLocalMalImportedList(storage);
    expect(readLocalMalImportedList(storage)).toHaveLength(0);
  });
});
