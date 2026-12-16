import { useEffect, useMemo, useRef, useState, type ChangeEvent } from "react";
import {
  AlertTriangle,
  BookmarkCheck,
  Check,
  ChevronDown,
  ChevronUp,
  ListChecks,
  Loader2,
  RotateCw,
  Trash2,
  Upload,
  X,
} from "lucide-react";
import {
  buildMalImportPreview,
  clearLocalMalImportedList,
  executeMalImport,
  formatMalEpisodeCount,
  formatMalSkipReason,
  formatMalUnmatchedReason,
  getSelectedMalEntries,
  parseMalAnimeXml,
  readLocalMalImportedList,
  readMalImportFile,
  removeLocalMalImportedEntry,
  type ImportedMalEntry,
  type MalImportProgress,
  type MalImportResult,
  type MalImportSelection,
  type MirrorApi,
  type ParsedMalExport,
} from "@mirror/client";

export interface MalImportSectionProps {
  api: Pick<MirrorApi, "getWatchlist" | "addWatchlist" | "mapMalIds">;
  variant?: "desktop" | "ios";
  onWatchlistUpdated?: () => Promise<void> | void;
  onToast?: (msg: string) => void;
  /** Override pacing between AniList batches (primarily for tests). */
  minBatchDelayMs?: number;
}

const FILE_ACCEPT =
  ".xml,.gz,.xml.gz,application/xml,text/xml,application/gzip,application/x-gzip";

export function MalImportSection({
  api,
  variant = "desktop",
  onWatchlistUpdated,
  onToast,
  minBatchDelayMs,
}: MalImportSectionProps) {
  const isIos = variant === "ios";
  const fileInputRef = useRef<HTMLInputElement | null>(null);
  const abortRef = useRef<AbortController | null>(null);

  const [parsed, setParsed] = useState<ParsedMalExport | null>(null);
  const [selection, setSelection] = useState<MalImportSelection>({
    includePlanToWatch: true,
    includeWatching: true,
    includeCompleted: true,
  });
  const [parseError, setParseError] = useState<string | null>(null);
  const [parsingFile, setParsingFile] = useState(false);

  const [importing, setImporting] = useState(false);
  const [progress, setProgress] = useState<MalImportProgress | null>(null);
  const [result, setResult] = useState<MalImportResult | null>(null);

  const [showUnmatched, setShowUnmatched] = useState(true);
  const [showSkipped, setShowSkipped] = useState(false);

  const [localEntries, setLocalEntries] = useState<ImportedMalEntry[]>(() =>
    readLocalMalImportedList(),
  );
  const [showLocalList, setShowLocalList] = useState(false);
  const [localFilter, setLocalFilter] = useState<"all" | "watching" | "completed">("all");
  const [confirmClearLocal, setConfirmClearLocal] = useState(false);

  useEffect(() => {
    return () => {
      abortRef.current?.abort();
      abortRef.current = null;
    };
  }, []);

  const preview = useMemo(
    () => (parsed ? buildMalImportPreview(parsed, selection, localEntries) : null),
    [parsed, selection, localEntries],
  );

  const localWatchingCount = useMemo(
    () => localEntries.filter((e) => e.status === "watching").length,
    [localEntries],
  );
  const localCompletedCount = useMemo(
    () => localEntries.filter((e) => e.status === "completed").length,
    [localEntries],
  );
  const filteredLocalEntries = useMemo(() => {
    if (localFilter === "all") return localEntries;
    return localEntries.filter((e) => e.status === localFilter);
  }, [localEntries, localFilter]);

  const handleOpenPicker = () => {
    if (importing || parsingFile) return;
    if (fileInputRef.current) {
      fileInputRef.current.value = "";
      fileInputRef.current.click();
    }
  };

  const handleFileSelected = async (e: ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;

    setParseError(null);
    setResult(null);
    setParsed(null);
    setParsingFile(true);

    try {
      const xml = await readMalImportFile(file);
      const nextParsed = parseMalAnimeXml(xml);
      setParsed(nextParsed);
      setSelection({
        includePlanToWatch: nextParsed.planToWatch.length > 0,
        includeWatching: nextParsed.watching.length > 0,
        includeCompleted: nextParsed.completed.length > 0,
      });
    } catch (err) {
      const msg =
        err instanceof Error && err.message
          ? err.message
          : "Could not read MyAnimeList export file.";
      setParseError(msg);
    } finally {
      setParsingFile(false);
    }
  };

  const handleCancelPreview = () => {
    setParsed(null);
    setParseError(null);
  };

  const handleCancelImport = () => {
    abortRef.current?.abort();
  };

  const handleConfirmImport = async () => {
    if (!parsed || importing) return;
    const selectedEntries = getSelectedMalEntries(parsed, selection);
    if (selectedEntries.length === 0) return;

    const controller = new AbortController();
    abortRef.current = controller;
    setImporting(true);
    setParseError(null);
    setProgress({
      phase: "mapping",
      completedBatches: 0,
      totalBatches: Math.max(1, Math.ceil(selectedEntries.length / 50)),
      processedEntries: 0,
      totalEntries: selectedEntries.length,
      matchedCount: 0,
    });

    try {
      const nextResult = await executeMalImport(
        selectedEntries,
        {
          getWatchlist: () => api.getWatchlist(),
          addWatchlist: (item) => api.addWatchlist(item),
          mapMalIds: (ids) => api.mapMalIds(ids),
          signal: controller.signal,
          minBatchDelayMs,
          onProgress: (p) => setProgress(p),
        },
        parsed.skipped,
      );

      setParsed(null);
      setResult(nextResult);
      setShowUnmatched(nextResult.unmatched.length > 0 && nextResult.unmatched.length <= 12);
      setShowSkipped(false);
      setLocalEntries(readLocalMalImportedList());

      if (nextResult.bookmarksAdded > 0) {
        try {
          await onWatchlistUpdated?.();
        } catch {
          // watchlist refresh failure does not roll back saved bookmarks
        }
      }

      const savedTotal =
        nextResult.bookmarksAdded + nextResult.watchingSaved + nextResult.completedSaved;
      if (nextResult.cancelled) {
        onToast?.("MAL import cancelled; completed items were saved");
      } else if (savedTotal > 0) {
        onToast?.(
          `Imported ${nextResult.bookmarksAdded} bookmark${nextResult.bookmarksAdded === 1 ? "" : "s"} and ${nextResult.watchingSaved + nextResult.completedSaved} list entr${nextResult.watchingSaved + nextResult.completedSaved === 1 ? "y" : "ies"}`,
        );
      } else if (nextResult.bookmarksAlreadyPresent > 0 && nextResult.unmatched.length === 0) {
        onToast?.("All selected MAL titles are already in your bookmarks");
      }
    } catch (err) {
      const msg =
        err instanceof Error && err.message ? err.message : "MAL import failed unexpectedly.";
      setParseError(msg);
    } finally {
      abortRef.current = null;
      setImporting(false);
      setProgress(null);
    }
  };

  const handleRetryUnmatched = async () => {
    if (!result || result.unmatched.length === 0 || importing) return;

    const retryEntries = result.unmatched.map((u) => u.entry);
    const controller = new AbortController();
    abortRef.current = controller;
    setImporting(true);
    setParseError(null);
    setProgress({
      phase: "mapping",
      completedBatches: 0,
      totalBatches: Math.max(1, Math.ceil(retryEntries.length / 50)),
      processedEntries: 0,
      totalEntries: retryEntries.length,
      matchedCount: 0,
    });

    try {
      const retryResult = await executeMalImport(retryEntries, {
        getWatchlist: () => api.getWatchlist(),
        addWatchlist: (item) => api.addWatchlist(item),
        mapMalIds: (ids) => api.mapMalIds(ids),
        signal: controller.signal,
        minBatchDelayMs,
        onProgress: (p) => setProgress(p),
      });

      const mergedResult: MalImportResult = {
        bookmarksAdded: result.bookmarksAdded + retryResult.bookmarksAdded,
        bookmarksAlreadyPresent:
          result.bookmarksAlreadyPresent + retryResult.bookmarksAlreadyPresent,
        watchingSaved: result.watchingSaved + retryResult.watchingSaved,
        completedSaved: result.completedSaved + retryResult.completedSaved,
        dedupedCount: result.dedupedCount + retryResult.dedupedCount,
        skipped: [...result.skipped, ...retryResult.skipped],
        unmatched: retryResult.unmatched,
        cancelled: retryResult.cancelled,
      };

      setResult(mergedResult);
      setShowUnmatched(mergedResult.unmatched.length > 0 && mergedResult.unmatched.length <= 12);
      setLocalEntries(readLocalMalImportedList());

      if (retryResult.bookmarksAdded > 0) {
        try {
          await onWatchlistUpdated?.();
        } catch {
          // ignore transient refresh failure
        }
      }

      const newlySaved =
        retryResult.bookmarksAdded + retryResult.watchingSaved + retryResult.completedSaved;
      if (newlySaved > 0) {
        onToast?.(`Retry matched ${newlySaved} additional title${newlySaved === 1 ? "" : "s"}`);
      } else if (retryResult.unmatched.length === 0) {
        onToast?.("All remaining titles resolved");
      } else {
        onToast?.(
          `${retryResult.unmatched.length} title${retryResult.unmatched.length === 1 ? "" : "s"} still unmatched`,
        );
      }
    } catch (err) {
      const msg =
        err instanceof Error && err.message ? err.message : "Retry failed unexpectedly.";
      setParseError(msg);
    } finally {
      abortRef.current = null;
      setImporting(false);
      setProgress(null);
    }
  };

  const handleRemoveLocalEntry = (malId: number) => {
    const next = removeLocalMalImportedEntry(malId);
    setLocalEntries(next);
  };

  const handleClearLocalList = () => {
    clearLocalMalImportedList();
    setLocalEntries([]);
    setConfirmClearLocal(false);
    setShowLocalList(false);
    onToast?.("Local imported MAL list cleared");
  };

  const progressPct =
    progress && progress.totalEntries > 0
      ? Math.min(100, Math.round((progress.processedEntries / progress.totalEntries) * 100))
      : 0;

  const btnHeight = isIos ? "min-h-[44px] px-3.5 rounded-xl text-[13px]" : "h-8 px-3 rounded-lg text-[12px]";
  const subBtnHeight = isIos
    ? "min-h-[44px] px-3 rounded-xl text-[12.5px]"
    : "h-7.5 px-2.5 rounded-lg text-[12px]";

  return (
    <div className={isIos ? "px-4 py-3 space-y-3" : "px-4 py-3.5 space-y-3"}>
      {/* Primary entry row */}
      <div className="flex items-center justify-between gap-3">
        <div className="min-w-0">
          <div className={isIos ? "text-[14px] font-medium text-[#f4f4f6]" : "text-[13.5px] font-medium text-[#f4f4f6]"}>
            MyAnimeList import
          </div>
          <div className={isIos ? "text-[12px] text-[#838391]" : "text-[11.5px] text-[#858593]"}>
            Choose your .xml or .xml.gz anime export.
          </div>
        </div>

        <input
          ref={fileInputRef}
          type="file"
          accept={FILE_ACCEPT}
          aria-label="Choose MyAnimeList XML or XML.gz export"
          onChange={(ev) => void handleFileSelected(ev)}
          className="sr-only"
        />

        <button
          type="button"
          disabled={importing || parsingFile}
          onClick={handleOpenPicker}
          className={`btn-press ${btnHeight} bg-white/[0.08] hover:bg-white/[0.14] text-[#f4f4f6] font-medium inline-flex items-center gap-1.5 shrink-0 cursor-pointer disabled:opacity-50`}
        >
          {parsingFile ? (
            <Loader2 className="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
          ) : (
            <Upload className="h-3.5 w-3.5" aria-hidden="true" />
          )}
          <span>{parsingFile ? "Reading…" : "Import XML"}</span>
        </button>
      </div>

      {/* Parse / validation error banner */}
      {parseError && (
        <div
          role="alert"
          className="rounded-lg bg-rose-500/10 border border-rose-500/25 px-3 py-2.5 flex items-start justify-between gap-2.5 text-[12px] text-rose-200"
        >
          <div className="flex items-start gap-2 min-w-0">
            <AlertTriangle className="h-4 w-4 shrink-0 mt-0.5 text-rose-300" aria-hidden="true" />
            <span className="leading-snug break-words">{parseError}</span>
          </div>
          <button
            type="button"
            aria-label="Dismiss MAL import error"
            onClick={() => setParseError(null)}
            className="text-rose-300/80 hover:text-rose-100 p-0.5 shrink-0 cursor-pointer"
          >
            <X className="h-3.5 w-3.5" />
          </button>
        </div>
      )}

      {/* Preview & Confirm panel */}
      {parsed && preview && !importing && !result && (
        <div className="rounded-xl bg-[#0b0b0e] border border-white/[0.08] p-3.5 space-y-3">
          <div className="flex items-center justify-between gap-2">
            <div>
              <div className="text-[13px] font-semibold text-[#f4f4f6]">Preview import</div>
              <div className="font-mono-num text-[11.5px] text-[#858593]">
                {parsed.totalRawEntries} entries found
                {preview.duplicateCount > 0 ? ` · ${preview.duplicateCount} duplicate${preview.duplicateCount === 1 ? "" : "s"} merged` : ""}
              </div>
            </div>
            <button
              type="button"
              onClick={handleCancelPreview}
              aria-label="Cancel MAL import preview"
              className="text-[#858593] hover:text-[#f4f4f6] p-1 cursor-pointer"
            >
              <X className="h-4 w-4" />
            </button>
          </div>

          {/* Selectable import buckets */}
          <div className="space-y-1.5">
            <label className="flex items-center justify-between gap-3 rounded-lg bg-[#111115] border border-white/[0.06] px-3 py-2 cursor-pointer">
              <div className="flex items-center gap-2.5 min-w-0">
                <input
                  type="checkbox"
                  checked={selection.includePlanToWatch}
                  disabled={preview.planToWatchCount === 0}
                  onChange={(e) =>
                    setSelection((prev) => ({ ...prev, includePlanToWatch: e.target.checked }))
                  }
                  className="accent-[#e5a93b] h-4 w-4 rounded cursor-pointer disabled:opacity-40"
                />
                <div className="min-w-0">
                  <div className="text-[12.5px] font-medium text-[#f4f4f6]">
                    Plan to Watch → Bookmarks
                  </div>
                  <div className="text-[11px] text-[#858593]">
                    Adds new anime to your Mirror watchlist
                  </div>
                </div>
              </div>
              <span className="font-mono-num text-[12px] text-[#d4d4dc] shrink-0">
                {preview.planToWatchCount}
              </span>
            </label>

            <label className="flex items-center justify-between gap-3 rounded-lg bg-[#111115] border border-white/[0.06] px-3 py-2 cursor-pointer">
              <div className="flex items-center gap-2.5 min-w-0">
                <input
                  type="checkbox"
                  checked={selection.includeWatching}
                  disabled={preview.watchingCount === 0}
                  onChange={(e) =>
                    setSelection((prev) => ({ ...prev, includeWatching: e.target.checked }))
                  }
                  className="accent-[#e5a93b] h-4 w-4 rounded cursor-pointer disabled:opacity-40"
                />
                <div className="min-w-0">
                  <div className="text-[12.5px] font-medium text-[#f4f4f6]">
                    Watching → Local imported list
                  </div>
                  <div className="text-[11px] text-[#858593]">
                    Saves status & watched episode counts locally
                  </div>
                </div>
              </div>
              <span className="font-mono-num text-[12px] text-[#d4d4dc] shrink-0">
                {preview.watchingCount}
              </span>
            </label>

            <label className="flex items-center justify-between gap-3 rounded-lg bg-[#111115] border border-white/[0.06] px-3 py-2 cursor-pointer">
              <div className="flex items-center gap-2.5 min-w-0">
                <input
                  type="checkbox"
                  checked={selection.includeCompleted}
                  disabled={preview.completedCount === 0}
                  onChange={(e) =>
                    setSelection((prev) => ({ ...prev, includeCompleted: e.target.checked }))
                  }
                  className="accent-[#e5a93b] h-4 w-4 rounded cursor-pointer disabled:opacity-40"
                />
                <div className="min-w-0">
                  <div className="text-[12.5px] font-medium text-[#f4f4f6]">
                    Completed → Local imported list
                  </div>
                  <div className="text-[11px] text-[#858593]">
                    Saves completed status & episode counts locally
                  </div>
                </div>
              </div>
              <span className="font-mono-num text-[12px] text-[#d4d4dc] shrink-0">
                {preview.completedCount}
              </span>
            </label>
          </div>

          {/* Sample entries */}
          {preview.sampleEntries.length > 0 && (
            <div className="rounded-lg bg-[#111115] border border-white/[0.06] divide-y divide-white/[0.05]">
              {preview.sampleEntries.map((entry) => (
                <div
                  key={entry.malId}
                  className="px-3 py-1.5 flex items-center justify-between gap-2 text-[12px]"
                >
                  <span className="text-[#f4f4f6] truncate min-w-0">{entry.title}</span>
                  <div className="flex items-center gap-2 shrink-0">
                    {entry.status !== "plan_to_watch" && (
                      <span className="font-mono-num text-[11px] text-[#858593]">
                        {formatMalEpisodeCount(entry.watchedEpisodes, entry.totalEpisodes)}
                      </span>
                    )}
                    <span
                      className={`text-[10.5px] px-1.5 py-0.5 rounded font-medium ${
                        entry.status === "plan_to_watch"
                          ? "bg-white/[0.07] text-[#d4d4dc]"
                          : entry.status === "watching"
                            ? "bg-[#e5a93b]/15 text-[#e5a93b]"
                            : "bg-emerald-500/15 text-emerald-300"
                      }`}
                    >
                      {entry.status === "plan_to_watch"
                        ? "Plan"
                        : entry.status === "watching"
                          ? "Watching"
                          : "Completed"}
                    </span>
                  </div>
                </div>
              ))}
              {preview.selectedCount > preview.sampleEntries.length && (
                <div className="px-3 py-1.5 font-mono-num text-[11px] text-[#858593]">
                  +{preview.selectedCount - preview.sampleEntries.length} more selected
                </div>
              )}
            </div>
          )}

          {/* Skipped breakdown + preservation notice */}
          <div className="space-y-1 text-[11.5px] text-[#858593]">
            {preview.totalSkippedCount > 0 && (
              <div>
                Skipped:{" "}
                {[
                  preview.skippedOnHoldCount > 0 ? `${preview.skippedOnHoldCount} On-Hold` : null,
                  preview.skippedDroppedCount > 0 ? `${preview.skippedDroppedCount} Dropped` : null,
                  preview.duplicateCount > 0 ? `${preview.duplicateCount} duplicate` : null,
                  preview.skippedOtherCount > 0 ? `${preview.skippedOtherCount} invalid/other` : null,
                ]
                  .filter(Boolean)
                  .join(" · ")}
              </div>
            )}
            <div>Mirror sends only anime IDs to AniList to match titles. Your export stays on this device.</div>
            <div>Existing bookmarks and watch history are preserved.</div>
          </div>

          <div className="flex items-center justify-end gap-2 pt-0.5">
            <button
              type="button"
              onClick={handleCancelPreview}
              className={`btn-press ${subBtnHeight} bg-white/[0.06] hover:bg-white/[0.11] text-[#d4d4dc] font-medium cursor-pointer`}
            >
              Cancel
            </button>
            <button
              type="button"
              disabled={preview.selectedCount === 0}
              onClick={() => void handleConfirmImport()}
              className={`btn-press ${subBtnHeight} bg-[#f4f4f6] hover:bg-white text-[#08080a] font-semibold cursor-pointer disabled:opacity-40 disabled:cursor-not-allowed`}
            >
              Confirm import ({preview.selectedCount})
            </button>
          </div>
        </div>
      )}

      {/* Active batch-mapping progress */}
      {importing && progress && (
        <div
          aria-live="polite"
          className="rounded-xl bg-[#0b0b0e] border border-white/[0.08] p-3.5 space-y-2.5"
        >
          <div className="flex items-center justify-between gap-2">
            <div className="flex items-center gap-2 min-w-0 text-[12.5px] text-[#f4f4f6]">
              <Loader2 className="h-3.5 w-3.5 animate-spin shrink-0 text-[#e5a93b]" aria-hidden="true" />
              <span className="truncate">
                {progress.phase === "rate_limit_wait"
                  ? `AniList rate limit — waiting ${progress.waitSeconds ?? 5}s…`
                  : progress.phase === "saving"
                    ? "Saving bookmarks & local list…"
                    : `Matching batch ${Math.min(progress.completedBatches + 1, progress.totalBatches)}/${progress.totalBatches} with AniList…`}
              </span>
            </div>
            <button
              type="button"
              onClick={handleCancelImport}
              className="btn-press text-[11.5px] text-[#9b9ba8] hover:text-[#f4f4f6] px-2 py-1 rounded bg-white/[0.06] shrink-0 cursor-pointer"
            >
              Cancel
            </button>
          </div>

          <div className="h-1.5 rounded-full bg-white/[0.08] overflow-hidden">
            <div
              className="h-full rounded-full bg-[#e5a93b] transition-[width] duration-200"
              style={{ width: `${Math.max(4, progressPct)}%` }}
            />
          </div>

          <div className="flex items-center justify-between font-mono-num text-[11px] text-[#858593]">
            <span>
              {progress.processedEntries} / {progress.totalEntries} checked
            </span>
            <span>{progress.matchedCount} matched</span>
          </div>
        </div>
      )}

      {/* Import result summary + unmatched/skipped + retry */}
      {result && !importing && (
        <div className="rounded-xl bg-[#0b0b0e] border border-white/[0.08] p-3.5 space-y-3">
          <div className="flex items-center justify-between gap-2">
            <div className="flex items-center gap-2">
              <BookmarkCheck className="h-4 w-4 text-emerald-300 shrink-0" aria-hidden="true" />
              <span className="text-[13px] font-semibold text-[#f4f4f6]">
                {result.cancelled ? "Import cancelled" : "Import complete"}
              </span>
            </div>
            <button
              type="button"
              onClick={() => setResult(null)}
              className="btn-press text-[11.5px] text-[#9b9ba8] hover:text-[#f4f4f6] px-2 py-0.5 rounded bg-white/[0.06] cursor-pointer"
            >
              Done
            </button>
          </div>

          <div className="grid grid-cols-2 sm:grid-cols-4 gap-2">
            <div className="rounded-lg bg-[#111115] border border-white/[0.06] px-2.5 py-2">
              <div className="font-mono-num text-[15px] font-semibold text-[#f4f4f6]">
                +{result.bookmarksAdded}
              </div>
              <div className="text-[11px] text-[#858593]">
                Bookmarks{result.bookmarksAlreadyPresent > 0 ? ` (${result.bookmarksAlreadyPresent} kept)` : ""}
              </div>
            </div>
            <div className="rounded-lg bg-[#111115] border border-white/[0.06] px-2.5 py-2">
              <div className="font-mono-num text-[15px] font-semibold text-[#e5a93b]">
                {result.watchingSaved}
              </div>
              <div className="text-[11px] text-[#858593]">Watching saved</div>
            </div>
            <div className="rounded-lg bg-[#111115] border border-white/[0.06] px-2.5 py-2">
              <div className="font-mono-num text-[15px] font-semibold text-emerald-300">
                {result.completedSaved}
              </div>
              <div className="text-[11px] text-[#858593]">Completed saved</div>
            </div>
            <div className="rounded-lg bg-[#111115] border border-white/[0.06] px-2.5 py-2">
              <div className="font-mono-num text-[15px] font-semibold text-[#d4d4dc]">
                {result.unmatched.length} / {result.skipped.length}
              </div>
              <div className="text-[11px] text-[#858593]">Unmatched / Skipped</div>
            </div>
          </div>

          {/* Unmatched / retryable entries */}
          {result.unmatched.length > 0 && (
            <div className="rounded-lg bg-[#111115] border border-amber-400/20 p-2.5 space-y-2">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <button
                  type="button"
                  onClick={() => setShowUnmatched((v) => !v)}
                  className="inline-flex items-center gap-1.5 text-[12px] font-medium text-amber-200 cursor-pointer"
                >
                  <span>Unmatched ({result.unmatched.length})</span>
                  {showUnmatched ? (
                    <ChevronUp className="h-3.5 w-3.5" />
                  ) : (
                    <ChevronDown className="h-3.5 w-3.5" />
                  )}
                </button>
                <button
                  type="button"
                  onClick={() => void handleRetryUnmatched()}
                  className={`btn-press ${subBtnHeight} bg-[#e5a93b] text-[#08080a] font-semibold inline-flex items-center gap-1.5 cursor-pointer`}
                >
                  <RotateCw className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>Retry unmatched ({result.unmatched.length})</span>
                </button>
              </div>

              {showUnmatched && (
                <div className="max-h-[168px] overflow-y-auto divide-y divide-white/[0.05] rounded-md bg-[#0b0b0e] border border-white/[0.05]">
                  {result.unmatched.map((item) => (
                    <div
                      key={`${item.entry.malId}-${item.reason}`}
                      className="px-2.5 py-1.5 flex items-center justify-between gap-2 text-[11.5px]"
                    >
                      <div className="min-w-0">
                        <div className="text-[#f4f4f6] truncate">{item.entry.title}</div>
                        <div className="font-mono-num text-[10.5px] text-[#858593]">
                          MAL #{item.entry.malId}
                          {item.entry.status !== "plan_to_watch"
                            ? ` · ${formatMalEpisodeCount(item.entry.watchedEpisodes, item.entry.totalEpisodes)}`
                            : ""}
                        </div>
                      </div>
                      <span className="text-[10.5px] text-amber-200/90 shrink-0">
                        {formatMalUnmatchedReason(item.reason)}
                      </span>
                    </div>
                  ))}
                </div>
              )}
            </div>
          )}

          {/* Skipped disclosure */}
          {result.skipped.length > 0 && (
            <div className="rounded-lg bg-[#111115] border border-white/[0.06] px-2.5 py-2 space-y-2">
              <button
                type="button"
                onClick={() => setShowSkipped((v) => !v)}
                className="w-full flex items-center justify-between text-[12px] text-[#9b9ba8] hover:text-[#f4f4f6] cursor-pointer"
              >
                <span>Skipped entries ({result.skipped.length})</span>
                {showSkipped ? (
                  <ChevronUp className="h-3.5 w-3.5" />
                ) : (
                  <ChevronDown className="h-3.5 w-3.5" />
                )}
              </button>

              {showSkipped && (
                <div className="max-h-[140px] overflow-y-auto divide-y divide-white/[0.05] rounded-md bg-[#0b0b0e] border border-white/[0.05]">
                  {result.skipped.map((item, idx) => (
                    <div
                      key={`${item.malId ?? "invalid"}-${idx}`}
                      className="px-2.5 py-1.5 flex items-center justify-between gap-2 text-[11.5px]"
                    >
                      <span className="text-[#d4d4dc] truncate min-w-0">{item.title}</span>
                      <span className="text-[10.5px] text-[#858593] shrink-0">
                        {formatMalSkipReason(item.reason)}
                      </span>
                    </div>
                  ))}
                </div>
              )}
            </div>
          )}
        </div>
      )}

      {/* Local imported MAL list (Watching & Completed + episode counts) */}
      {localEntries.length > 0 && (
        <div className="rounded-xl bg-[#0b0b0e] border border-white/[0.07] overflow-hidden">
          <div className="px-3 py-2 flex items-center justify-between gap-2">
            <div className="flex items-center gap-2 min-w-0">
              <ListChecks className="h-3.5 w-3.5 text-[#9b9ba8] shrink-0" aria-hidden="true" />
              <span className="font-mono-num text-[11.5px] text-[#d4d4dc] truncate">
                Local imported list · {localWatchingCount} watching · {localCompletedCount} completed
              </span>
            </div>
            <button
              type="button"
              onClick={() => {
                setShowLocalList((v) => !v);
                setConfirmClearLocal(false);
              }}
              className="btn-press text-[11.5px] text-[#9b9ba8] hover:text-[#f4f4f6] inline-flex items-center gap-1 px-2 py-1 rounded bg-white/[0.05] shrink-0 cursor-pointer"
            >
              <span>{showLocalList ? "Hide" : "View"}</span>
              {showLocalList ? (
                <ChevronUp className="h-3 w-3" />
              ) : (
                <ChevronDown className="h-3 w-3" />
              )}
            </button>
          </div>

          {showLocalList && (
            <div className="border-t border-white/[0.06] p-2.5 space-y-2.5">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="inline-flex p-0.5 rounded-lg bg-[#111115] border border-white/[0.07]">
                  {(
                    [
                      ["all", `All (${localEntries.length})`],
                      ["watching", `Watching (${localWatchingCount})`],
                      ["completed", `Completed (${localCompletedCount})`],
                    ] as const
                  ).map(([id, label]) => (
                    <button
                      key={id}
                      type="button"
                      onClick={() => setLocalFilter(id)}
                      className={`btn-press h-6.5 px-2.5 rounded-md text-[11px] font-medium cursor-pointer ${
                        localFilter === id
                          ? "bg-[#f4f4f6] text-[#08080a]"
                          : "text-[#8a8a98] hover:text-[#f4f4f6]"
                      }`}
                    >
                      {label}
                    </button>
                  ))}
                </div>

                {confirmClearLocal ? (
                  <div className="flex items-center gap-1.5">
                    <button
                      type="button"
                      onClick={() => setConfirmClearLocal(false)}
                      className="btn-press h-6.5 px-2 rounded-md bg-white/[0.06] text-[11px] text-[#d4d4dc] cursor-pointer"
                    >
                      Cancel
                    </button>
                    <button
                      type="button"
                      onClick={handleClearLocalList}
                      className="btn-press h-6.5 px-2.5 rounded-md bg-rose-500/25 border border-rose-400/40 text-[11px] font-semibold text-rose-100 inline-flex items-center gap-1 cursor-pointer"
                    >
                      <Check className="h-3 w-3" />
                      <span>Clear</span>
                    </button>
                  </div>
                ) : (
                  <button
                    type="button"
                    onClick={() => setConfirmClearLocal(true)}
                    className="btn-press h-6.5 px-2 rounded-md bg-rose-500/10 hover:bg-rose-500/20 border border-rose-500/20 text-[11px] text-rose-200 inline-flex items-center gap-1 cursor-pointer"
                  >
                    <Trash2 className="h-3 w-3" />
                    <span>Clear list</span>
                  </button>
                )}
              </div>

              <div className="max-h-[240px] overflow-y-auto divide-y divide-white/[0.05] rounded-lg bg-[#111115] border border-white/[0.06]">
                {filteredLocalEntries.length === 0 ? (
                  <div className="px-3 py-4 text-center text-[11.5px] text-[#858593]">
                    No entries in this filter.
                  </div>
                ) : (
                  filteredLocalEntries.map((entry) => (
                    <div
                      key={entry.malId}
                      className="px-3 py-2 flex items-center justify-between gap-2 text-[12px]"
                    >
                      <div className="min-w-0">
                        <div className="text-[#f4f4f6] font-medium truncate">{entry.title}</div>
                        <div className="font-mono-num text-[11px] text-[#858593]">
                          {formatMalEpisodeCount(entry.watchedEpisodes, entry.totalEpisodes)}
                          {entry.score !== null ? ` · ${entry.score}/10` : ""}
                          {entry.year ? ` · ${entry.year}` : ""}
                        </div>
                      </div>
                      <div className="flex items-center gap-2 shrink-0">
                        <span
                          className={`text-[10.5px] px-1.5 py-0.5 rounded font-medium ${
                            entry.status === "watching"
                              ? "bg-[#e5a93b]/15 text-[#e5a93b]"
                              : "bg-emerald-500/15 text-emerald-300"
                          }`}
                        >
                          {entry.status === "watching" ? "Watching" : "Completed"}
                        </span>
                        <button
                          type="button"
                          aria-label={`Remove ${entry.title} from local MAL list`}
                          onClick={() => handleRemoveLocalEntry(entry.malId)}
                          className="text-[#858593] hover:text-rose-200 p-0.5 cursor-pointer"
                        >
                          <X className="h-3.5 w-3.5" />
                        </button>
                      </div>
                    </div>
                  ))
                )}
              </div>
            </div>
          )}
        </div>
      )}
    </div>
  );
}
