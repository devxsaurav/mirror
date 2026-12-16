import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import {
  clearLocalMalImportedList,
  type MalBatchMapResponse,
  type WatchlistItem,
} from "@mirror/client";
import { MalImportSection } from "../MalImportSection.tsx";

function makeXmlFile(xml: string, name = "animelist.xml"): File {
  const file = new File([xml], name, { type: "application/xml" });
  const encoded = new TextEncoder().encode(xml);
  Object.defineProperty(file, "arrayBuffer", {
    value: async () => encoded.buffer.slice(encoded.byteOffset, encoded.byteOffset + encoded.byteLength),
  });
  return file;
}

const SAMPLE_XML = `<?xml version="1.0" encoding="UTF-8"?>
<myanimelist>
  <myinfo><user_export_type>1</user_export_type></myinfo>
  <anime>
    <series_animedb_id>1</series_animedb_id>
    <series_title><![CDATA[Cowboy Bebop]]></series_title>
    <series_type>TV</series_type>
    <series_episodes>26</series_episodes>
    <my_watched_episodes>0</my_watched_episodes>
    <my_status>Plan to Watch</my_status>
  </anime>
  <anime>
    <series_animedb_id>2</series_animedb_id>
    <series_title><![CDATA[Frieren]]></series_title>
    <series_type>TV</series_type>
    <series_episodes>28</series_episodes>
    <my_watched_episodes>0</my_watched_episodes>
    <my_status>Plan to Watch</my_status>
  </anime>
  <anime>
    <series_animedb_id>3</series_animedb_id>
    <series_title><![CDATA[Dandadan]]></series_title>
    <series_type>TV</series_type>
    <series_episodes>12</series_episodes>
    <my_watched_episodes>7</my_watched_episodes>
    <my_status>Watching</my_status>
  </anime>
  <anime>
    <series_animedb_id>4</series_animedb_id>
    <series_title><![CDATA[Mob Psycho 100]]></series_title>
    <series_type>TV</series_type>
    <series_episodes>12</series_episodes>
    <my_watched_episodes>12</my_watched_episodes>
    <my_score>9</my_score>
    <my_status>Completed</my_status>
  </anime>
  <anime>
    <series_animedb_id>5</series_animedb_id>
    <series_title><![CDATA[Unmatched Title]]></series_title>
    <my_status>Plan to Watch</my_status>
  </anime>
  <anime>
    <series_animedb_id>6</series_animedb_id>
    <series_title><![CDATA[Paused Show]]></series_title>
    <my_status>On-Hold</my_status>
  </anime>
</myanimelist>`;

describe("MalImportSection", () => {
  beforeEach(() => {
    clearLocalMalImportedList();
  });

  afterEach(() => {
    cleanup();
    clearLocalMalImportedList();
  });

  it("previews parsed entries, imports bookmarks & local list on confirm, preserves existing bookmarks, and retries unmatched", async () => {
    const watchlist: WatchlistItem[] = [
      {
        ott: "anime",
        titleId: "1001",
        kind: "series",
        title: "Cowboy Bebop",
        year: "1998",
        poster: "",
        backdrop: "",
        addedAt: 100,
      },
    ];
    let mapCallCount = 0;
    const mockApi = {
      getWatchlist: vi.fn(async () => [...watchlist]),
      addWatchlist: vi.fn(async (item: WatchlistItem) => {
        watchlist.push(item);
        return true;
      }),
      mapMalIds: vi.fn(async (ids: number[]): Promise<MalBatchMapResponse> => {
        mapCallCount++;
        if (mapCallCount === 1) {
          return {
            matched: [
              { malId: 1, anilistId: 1001, title: "Cowboy Bebop", year: "1998", poster: "", backdrop: "", episodes: 26, format: "TV" },
              { malId: 2, anilistId: 1002, title: "Frieren", year: "2023", poster: "", backdrop: "", episodes: 28, format: "TV" },
              { malId: 3, anilistId: 1003, title: "Dandadan", year: "2024", poster: "", backdrop: "", episodes: 12, format: "TV" },
              { malId: 4, anilistId: 1004, title: "Mob Psycho 100", year: "2016", poster: "", backdrop: "", episodes: 12, format: "TV" },
            ],
            rateLimited: false,
            retryAfterSec: null,
            rateLimitRemaining: 28,
          };
        }
        expect(ids).toEqual([5]);
        return {
          matched: [
            { malId: 5, anilistId: 1005, title: "Matched On Retry", year: "2025", poster: "", backdrop: "", episodes: 12, format: "TV" },
          ],
          rateLimited: false,
          retryAfterSec: null,
          rateLimitRemaining: 27,
        };
      }),
    };
    const onWatchlistUpdated = vi.fn();

    render(
      <MalImportSection
        api={mockApi}
        variant="desktop"
        onWatchlistUpdated={onWatchlistUpdated}
        minBatchDelayMs={0}
      />,
    );

    const fileInput = screen.getByLabelText(/Choose MyAnimeList XML/i);
    fireEvent.change(fileInput, { target: { files: [makeXmlFile(SAMPLE_XML)] } });

    // Preview screen appears before any AniList/watchlist API calls
    await screen.findByText("Preview import");
    expect(screen.getByText(/Existing bookmarks and watch history are preserved/i)).toBeTruthy();
    expect(screen.getByText(/Skipped: 1 On-Hold/i)).toBeTruthy();
    expect(mockApi.mapMalIds).not.toHaveBeenCalled();

    // Confirm import
    fireEvent.click(screen.getByRole("button", { name: /Confirm import \(5\)/i }));

    await screen.findByText("Import complete");
    expect(mockApi.addWatchlist).toHaveBeenCalledTimes(1);
    expect(mockApi.addWatchlist).toHaveBeenCalledWith(
      expect.objectContaining({ ott: "anime", titleId: "1002", title: "Frieren" }),
    );
    expect(onWatchlistUpdated).toHaveBeenCalledTimes(1);

    // Unmatched entry is listed with Retry button
    expect(screen.getByText("Unmatched Title")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /Retry unmatched \(1\)/i }));

    await waitFor(() => {
      expect(mockApi.mapMalIds).toHaveBeenCalledTimes(2);
    });
    expect(screen.queryByRole("button", { name: /Retry unmatched/i })).toBeNull();
    expect(mockApi.addWatchlist).toHaveBeenCalledTimes(2);

    // Local imported list displays Watching & Completed entries with episode counts
    fireEvent.click(screen.getByRole("button", { name: /^View$/i }));
    expect(screen.getByText("Dandadan")).toBeTruthy();
    expect(screen.getByText(/7 \/ 12 eps/i)).toBeTruthy();
    expect(screen.getByText("Mob Psycho 100")).toBeTruthy();
    expect(screen.getByText(/12 \/ 12 eps/i)).toBeTruthy();
  });

  it("rejects unsafe XML with DTD declarations without calling backend APIs", async () => {
    const mockApi = {
      getWatchlist: vi.fn(async () => []),
      addWatchlist: vi.fn(async () => true),
      mapMalIds: vi.fn(async () => ({
        matched: [],
        rateLimited: false,
        retryAfterSec: null,
        rateLimitRemaining: null,
      })),
    };

    render(<MalImportSection api={mockApi} variant="ios" minBatchDelayMs={0} />);

    const unsafeXml = `<!DOCTYPE myanimelist [<!ENTITY a "x">]><myanimelist></myanimelist>`;
    const fileInput = screen.getByLabelText(/Choose MyAnimeList XML/i);
    fireEvent.change(fileInput, { target: { files: [makeXmlFile(unsafeXml)] } });

    const alert = await screen.findByRole("alert");
    expect(alert.textContent).toMatch(/DTD and entity declarations are not allowed/i);
    expect(mockApi.mapMalIds).not.toHaveBeenCalled();
    expect(mockApi.addWatchlist).not.toHaveBeenCalled();
  });
});
