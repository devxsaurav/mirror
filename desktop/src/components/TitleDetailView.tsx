import { createProgressWriter } from "../api";
import { useLibraryStore } from "@mirror/client";
import { viewerError as mapFriendlyError } from "../viewerError";
import { useEffect, useId, useMemo, useRef, useState, type FormEvent } from "react";
import {
  ArrowLeft,
  Bookmark,
  Check,
  CheckCircle2,
  Circle,
  Download,
  ExternalLink,
  HardDrive,
  Loader2,
  MoreHorizontal,
  Pause,
  Play,
  Star,
  Tv,
  X,
} from "lucide-react";
import { api, formatTime, parseRuntimeSeconds, proxyImg } from "../api";
import type {
  ActivePlaybackTarget,
  AppSettings,
  CastPlaybackStatus,
  DownloadRecord,
  EnrichedMetadata,
  Episode,
  Ott,
  SavedTvDevice,
  Season,
  TitleBundle,
  WatchProgress,
} from "../types";
import {
  applyDownloadChoice,
  type DownloadChoice,
  findSeasonForSelection,
  getAnimeAudioFromIds,
  getAnimeAudioLabel,
  getReleasedEpisodeCount,
  isAnimeOtt,
  isVegaOtt,
  isWatchProgressCompleted,
  pickInitialSeasonId,
  remapAnimeEpisodesAudio,
  resolveAnimePreferences,
  resolveSeasonEditionId,
  resolveWatchProgressMs,
  switchAnimeSeasonAudio,
  validateAnimeEpisodeJump,
  type AnimeAudioEdition,
  type SeriesPrimaryCta,
} from "@mirror/client";
import {
  CastStrip,
  DetailFacts,
  filterNonImdbDetailFacts,
  GenrePills,
  MediaImage,
  OttBadge,
  resolveTitleScoreBadge,
  Select,
  useTitleCast,
  useTitleImdbRating,
  type TitleCastMember,
} from "@mirror/ui";
import { isCastStatusActive } from "./CastMiniBar";
import {
  ConfirmActionModal,
  DownloadPickerModal,
  shouldConfirmBatchCancel,
  shouldConfirmDownloadCancel,
  useExitPresence,
  type DownloadItemReq,
  type DownloadPickerTarget,
} from "./DownloadPickerModal";
import { MoreLikeThisSection } from "./MoreLikeThisSection";

const IS_MAC =
  typeof navigator !== "undefined" &&
  /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent);

export type DetailSectionId = "episodes" | "similar" | "cast";

/** Series pages place Episodes above More like this and Cast (audit A3). */
export function getDetailSectionOrder(type: "movie" | "series"): readonly DetailSectionId[] {
  return type === "series" ? ["episodes", "similar", "cast"] : ["cast", "similar"];
}

/** Switches the sticky header to a solid surface once scrolled past the hero top edge (audit D11). */
export function isHeaderScrolled(scrollTop: number): boolean {
  return scrollTop > 40;
}

/** Resolves effective anime edition while honoring a title-only Sub/Dub override (audit A4). */
export function resolveTitleAudioEdition({
  selectedSeasonId,
  titleAudioOverride,
  preferredAnimeAudio,
}: {
  selectedSeasonId: string;
  titleAudioOverride: AnimeAudioEdition | null;
  preferredAnimeAudio: AnimeAudioEdition;
}): AnimeAudioEdition {
  return (
    titleAudioOverride ??
    getAnimeAudioFromIds(undefined, selectedSeasonId) ??
    preferredAnimeAudio
  );
}

interface TitleDetailViewProps {
  ott: Ott;
  titleId: string;
  proxyBaseUrl: string;
  settings: AppSettings;
  downloads: DownloadRecord[];
  mpvAvailable: boolean;
  ffmpegAvailable: boolean;
  isMac?: boolean;
  isWindowFullscreen?: boolean;
  activeTv: SavedTvDevice | null;
  tvReachable: boolean;
  activeCastStatus: CastPlaybackStatus;
  castingContentId: string | null;
  progressSyncVersion: number;
  onBack: () => void;
  onOpenTitle: (ott: Ott, id: string) => void;
  onPlay: (target: ActivePlaybackTarget, forceMpv?: boolean) => void;
  onCastToTv: (target: ActivePlaybackTarget) => void;
  onOpenTvRemote: () => void;
  onEnqueueDownload: (req: DownloadItemReq) => void;
  onEnqueueDownloadBatch: (items: DownloadItemReq[], label: string) => void;
  onPauseDownload: (id: string) => void;
  onResumeDownload: (id: string) => void;
  onCancelDownload: (id: string) => void;
  onWatchlistChanged: (added: boolean) => void;
  onProgressChanged: () => void;
  onToast: (msg: string) => void;
}

interface CancelConfirmState {
  ids: string[];
  title: string;
  description: string;
}

function OverflowMenu({
  open,
  onClose,
  triggerRef,
  ariaLabel,
  align = "right",
  children,
}: {
  open: boolean;
  onClose: () => void;
  triggerRef?: React.RefObject<HTMLElement | null>;
  ariaLabel: string;
  align?: "left" | "right";
  children: React.ReactNode;
}) {
  const { rendered, exiting } = useExitPresence(open, 120);
  const menuRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    if (!open) return;
    const onPointerDown = (e: PointerEvent) => {
      const node = e.target as Node;
      if (menuRef.current?.contains(node)) return;
      if (triggerRef?.current?.contains(node)) return;
      onClose();
    };
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.preventDefault();
        e.stopPropagation();
        onClose();
      }
    };
    document.addEventListener("pointerdown", onPointerDown);
    document.addEventListener("keydown", onKeyDown);
    return () => {
      document.removeEventListener("pointerdown", onPointerDown);
      document.removeEventListener("keydown", onKeyDown);
    };
  }, [open, onClose, triggerRef]);

  if (!rendered) return null;

  return (
    <div
      ref={menuRef}
      role="menu"
      aria-label={ariaLabel}
      className={`absolute top-full mt-1.5 z-40 min-w-[200px] rounded-xl surface-popover p-1.5 space-y-0.5 ${
        align === "left" ? "left-0 origin-top-left" : "right-0 origin-top-right"
      } transition-[opacity,transform] duration-[120ms] ease-out ${
        exiting
          ? "opacity-0 scale-[0.97] pointer-events-none"
          : "animate-popover opacity-100 scale-100"
      }`}
    >
      {children}
    </div>
  );
}

export function TitleDetailView({
  ott,
  titleId,
  proxyBaseUrl,
  settings,
  downloads,
  mpvAvailable,
  ffmpegAvailable,
  isMac = IS_MAC,
  isWindowFullscreen = false,
  activeTv,
  tvReachable,
  activeCastStatus,
  castingContentId,
  progressSyncVersion,
  onBack,
  onOpenTitle,
  onPlay,
  onCastToTv,
  onOpenTvRemote,
  onEnqueueDownload,
  onEnqueueDownloadBatch,
  onPauseDownload,
  onResumeDownload,
  onCancelDownload,
  onWatchlistChanged,
  onProgressChanged,
  onToast,
}: TitleDetailViewProps) {
  const [bundle, setBundle] = useState<TitleBundle | null>(null);
  const [progressMap, setProgressMap] = useState<Record<string, WatchProgress>>({});
  const [episodes, setEpisodes] = useState<Episode[]>([]);
  const [selectedSeasonId, setSelectedSeasonId] = useState<string>("");
  const [titleAudioOverride, setTitleAudioOverride] = useState<AnimeAudioEdition | null>(null);
  const [nextPage, setNextPage] = useState<number | null>(null);
  const [saveProgress] = useState(createProgressWriter);
  const [loadingSeason, setLoadingSeason] = useState(false);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [reloadNonce, setReloadNonce] = useState(0);
  const [inWatchlist, setInWatchlist] = useState(false);
  const watchlist = useLibraryStore((state) => state.watchlist);
  useEffect(() => {
    setInWatchlist(watchlist.some((item) => item.ott === ott && item.titleId === titleId));
  }, [watchlist, ott, titleId]);
  const [metaState, setMetaState] = useState<{ key: string; data: EnrichedMetadata } | null>(null);
  const [seriesCta, setSeriesCta] = useState<SeriesPrimaryCta | null>(null);
  const [queueingBulk, setQueueingBulk] = useState<"season" | "show" | null>(null);
  const [pickerTarget, setPickerTarget] = useState<DownloadPickerTarget | null>(null);
  const [pickerBatchLabel, setPickerBatchLabel] = useState<string | null>(null);
  const [cancelConfirm, setCancelConfirm] = useState<CancelConfirmState | null>(null);
  const [heroMenuOpen, setHeroMenuOpen] = useState(false);
  const [openEpisodeMenuId, setOpenEpisodeMenuId] = useState<string | null>(null);
  const [headerSolid, setHeaderSolid] = useState(false);
  const [loadedMinPage, setLoadedMinPage] = useState(1);
  const [episodeJumpInput, setEpisodeJumpInput] = useState("");
  const [episodeJumpError, setEpisodeJumpError] = useState<string | null>(null);
  const [episodeJumpStatus, setEpisodeJumpStatus] = useState("");
  const [jumpingEpisode, setJumpingEpisode] = useState(false);
  const [highlightedEpisodeNum, setHighlightedEpisodeNum] = useState<number | null>(null);
  const [jumpScrollSeq, setJumpScrollSeq] = useState(0);
  const seasonReqIdRef = useRef(0);
  const scrollContainerRef = useRef<HTMLDivElement | null>(null);
  const jumpInputId = useId();
  const jumpErrorId = useId();
  const jumpInputRef = useRef<HTMLInputElement | null>(null);
  const heroMenuTriggerRef = useRef<HTMLButtonElement | null>(null);
  const episodeMenuTriggerRefs = useRef<Map<string, HTMLButtonElement>>(new Map());
  const episodeRowRefs = useRef<Map<number, HTMLDivElement>>(new Map());
  const episodeActionRefs = useRef<Map<number, HTMLButtonElement>>(new Map());
  const preferredAnimeAudio = resolveAnimePreferences(settings).audioEdition;
  const prevPreferredAudioRef = useRef<AnimeAudioEdition>(preferredAnimeAudio);
  const fetchedTitleImdb = useTitleImdbRating(bundle?.detail ?? null, api.getTitleImdbRating);
  const fetchedCast = useTitleCast(bundle?.detail ?? null, api.getTitleCast);

  // Respect title-only Sub/Dub override if the user changed global preferences while on this page.
  useEffect(() => {
    if (prevPreferredAudioRef.current === preferredAnimeAudio) return;
    prevPreferredAudioRef.current = preferredAnimeAudio;
    if (!isAnimeOtt(ott) || titleAudioOverride !== null) return;
    setSelectedSeasonId((curr) =>
      curr ? switchAnimeSeasonAudio(curr, preferredAnimeAudio) ?? curr : curr,
    );
    setEpisodes((prev) => remapAnimeEpisodesAudio(prev, preferredAnimeAudio));
  }, [ott, preferredAnimeAudio, titleAudioOverride]);

  useEffect(() => {
    if (highlightedEpisodeNum === null || jumpScrollSeq === 0) return;
    const row = episodeRowRefs.current.get(highlightedEpisodeNum);
    if (!row) return;
    const prefersReducedMotion =
      typeof window !== "undefined" &&
      typeof window.matchMedia === "function" &&
      window.matchMedia("(prefers-reduced-motion: reduce)").matches;
    row.scrollIntoView({
      behavior: prefersReducedMotion ? "auto" : "smooth",
      block: "center",
    });
    const actionBtn = episodeActionRefs.current.get(highlightedEpisodeNum);
    if (actionBtn) {
      actionBtn.focus({ preventScroll: true });
    }
  }, [highlightedEpisodeNum, jumpScrollSeq, episodes]);

  useEffect(() => {
    let active = true;
    setLoading(true);
    setError(null);
    setBundle(null);
    setMetaState(null);
    setTitleAudioOverride(null);
    setHeroMenuOpen(false);
    setOpenEpisodeMenuId(null);
    setPickerTarget(null);
    setPickerBatchLabel(null);
    setCancelConfirm(null);
    setHeaderSolid(false);
    setLoadedMinPage(1);
    setEpisodeJumpInput("");
    setEpisodeJumpError(null);
    setEpisodeJumpStatus("");
    setJumpingEpisode(false);
    setHighlightedEpisodeNum(null);
    setJumpScrollSeq(0);

    api
      .getTitle(ott, titleId)
      .then((res) => {
        if (!active) return;
        const sortedSeasons = [...res.detail.seasons].sort(
          (a, b) => a.number - b.number,
        );
        const normalizedBundle: TitleBundle = {
          ...res,
          detail: {
            ...res.detail,
            seasons: sortedSeasons,
          },
        };
        setBundle(normalizedBundle);
        setProgressMap(res.progress);
        setInWatchlist(res.inWatchlist);

        if (res.detail.type === "series" && sortedSeasons.length > 0) {
          const hasAnyProgress = Object.keys(res.progress).length > 0;
          let desiredSeasonId = pickInitialSeasonId(
            sortedSeasons,
            res.progress,
            res.detail.seasonId,
          );
          if (isAnimeOtt(ott) && !hasAnyProgress) {
            const prefAudio = resolveAnimePreferences(settings).audioEdition;
            // Preserve the requested AniList release (detail.seasonId) when user opens Season 2+
            const targetSeason =
              findSeasonForSelection(sortedSeasons, res.detail.seasonId) ??
              findSeasonForSelection(sortedSeasons, desiredSeasonId) ??
              sortedSeasons[0];
            if (targetSeason) {
              desiredSeasonId = resolveSeasonEditionId(targetSeason, prefAudio, ott);
            }
          }
          setSelectedSeasonId(desiredSeasonId);
          if (desiredSeasonId && desiredSeasonId !== res.detail.seasonId) {
            setEpisodes([]);
            setNextPage(null);
            setLoadingSeason(true);
            api
              .getSeason(ott, desiredSeasonId, 1)
              .then((page) => {
                if (!active) return;
                setEpisodes(page.items);
                setNextPage(page.nextPage);
              })
              .catch(() => {
                if (!active) return;
                if (isAnimeOtt(ott)) {
                  const audio = getAnimeAudioFromIds(undefined, desiredSeasonId);
                  if (
                    audio &&
                    res.detail.episodes &&
                    switchAnimeSeasonAudio(res.detail.seasonId, audio) === desiredSeasonId
                  ) {
                    setEpisodes(remapAnimeEpisodesAudio(res.detail.episodes.items, audio));
                    setNextPage(res.detail.episodes.nextPage);
                  } else {
                    setError("Couldn't load episodes for this season. Try again.");
                  }
                  return;
                }
                setSelectedSeasonId(res.detail.seasonId);
                setEpisodes(res.detail.episodes?.items ?? []);
                setNextPage(res.detail.episodes?.nextPage ?? null);
              })
              .finally(() => active && setLoadingSeason(false));
          } else {
            setEpisodes(res.detail.episodes?.items ?? []);
            setNextPage(res.detail.episodes?.nextPage ?? null);
          }
        } else {
          setSelectedSeasonId(res.detail.seasonId);
          setEpisodes(res.detail.episodes?.items ?? []);
          setNextPage(res.detail.episodes?.nextPage ?? null);
        }

        if (settings.tmdbApiKey && !isAnimeOtt(ott)) {
          const detailKey = `${res.detail.ott}:${res.detail.id}`;
          api
            .getEnrichedMetadata(res.detail.title, res.detail.year, res.detail.type)
            .then((m) => {
              if (active && m) {
                setMetaState({ key: detailKey, data: m });
              }
            })
            .catch(() => {});
        }
      })
      .catch((e) => active && setError(String(e)))
      .finally(() => active && setLoading(false));

    return () => {
      active = false;
    };
  }, [ott, titleId, settings.tmdbApiKey, reloadNonce]);

  // Silently refresh watch progress when TV syncs progress updates while this view is open
  useEffect(() => {
    if (progressSyncVersion === 0) return;
    let active = true;
    api
      .getTitle(ott, titleId)
      .then((res) => {
        if (active) setProgressMap(res.progress);
      })
      .catch(() => {});
    return () => {
      active = false;
    };
  }, [progressSyncVersion, ott, titleId]);

  // Resolve primary CTA for series via Rust core (Resume / Play next / Watch Again / Play S1 E1)
  useEffect(() => {
    if (!bundle || bundle.detail.type !== "series") {
      setSeriesCta(null);
      return;
    }
    let active = true;
    const matchedSeason = findSeasonForSelection(bundle.detail.seasons, selectedSeasonId);
    const selectedSeason = matchedSeason
      ? { ...matchedSeason, id: selectedSeasonId || matchedSeason.id }
      : null;
    api
      .resolveSeriesPrimaryCta({
        ott: bundle.detail.ott,
        titleId: bundle.detail.id,
        selectedSeason,
        episodes,
        defaultStillUrl: bundle.detail.backdrop || bundle.detail.poster,
      })
      .then((cta) => {
        if (active) setSeriesCta(cta);
      })
      .catch(() => {});
    return () => {
      active = false;
    };
  }, [bundle, selectedSeasonId, episodes, progressMap]);

  const handleSelectSeason = async (seasonId: string) => {
    const reqId = ++seasonReqIdRef.current;
    setSelectedSeasonId(seasonId);
    setOpenEpisodeMenuId(null);
    setLoadedMinPage(1);
    setEpisodeJumpInput("");
    setEpisodeJumpError(null);
    setEpisodeJumpStatus("");
    setJumpingEpisode(false);
    setHighlightedEpisodeNum(null);
    setLoadingSeason(true);
    try {
      const page = await api.getSeason(ott, seasonId, 1);
      if (seasonReqIdRef.current !== reqId) return;
      setEpisodes(page.items);
      setNextPage(page.nextPage);
    } catch (e) {
      if (seasonReqIdRef.current === reqId) {
        onToast(mapFriendlyError(e, "Couldn't load this season. Try again."));
      }
    } finally {
      if (seasonReqIdRef.current === reqId) {
        setLoadingSeason(false);
      }
    }
  };

  const handleSwitchTitleAudio = (nextAudio: AnimeAudioEdition) => {
    if (!bundle || !isAnimeOtt(bundle.detail.ott)) return;
    setTitleAudioOverride(nextAudio);
    const activeSeason = findSeasonForSelection(bundle.detail.seasons, selectedSeasonId);
    const nextSeasonId = activeSeason
      ? resolveSeasonEditionId(activeSeason, nextAudio, bundle.detail.ott)
      : (switchAnimeSeasonAudio(selectedSeasonId, nextAudio) ?? selectedSeasonId);
    if (nextSeasonId !== selectedSeasonId) {
      setSelectedSeasonId(nextSeasonId);
    }
    setEpisodes((prev) => remapAnimeEpisodesAudio(prev, nextAudio));
    setEpisodeJumpError(null);
    setOpenEpisodeMenuId(null);
  };

  const handleLoadEarlierEpisodes = async () => {
    if (loadedMinPage <= 1 || !selectedSeasonId || loadingSeason || jumpingEpisode) return;
    const prevPage = loadedMinPage - 1;
    const reqId = ++seasonReqIdRef.current;
    setLoadingSeason(true);
    try {
      const page = await api.getSeason(ott, selectedSeasonId, prevPage);
      if (seasonReqIdRef.current !== reqId) return;
      setEpisodes((prev) => {
        const seen = new Set(page.items.map((item) => item.id));
        return [...page.items, ...prev.filter((item) => !seen.has(item.id))];
      });
      setLoadedMinPage(prevPage);
    } catch (e) {
      if (seasonReqIdRef.current === reqId) {
        onToast(mapFriendlyError(e, "Couldn't load earlier episodes. Try again."));
      }
    } finally {
      if (seasonReqIdRef.current === reqId) {
        setLoadingSeason(false);
      }
    }
  };

  const handleLoadMoreEpisodes = async () => {
    if (!nextPage || !selectedSeasonId) return;
    setLoadingSeason(true);
    try {
      const page = await api.getSeason(ott, selectedSeasonId, nextPage);
      setEpisodes((prev) => {
        const seen = new Set(prev.map((item) => item.id));
        return [...prev, ...page.items.filter((item) => !seen.has(item.id))];
      });
      setNextPage(page.nextPage);
    } catch (e) {
      onToast(mapFriendlyError(e, "Couldn't load more episodes. Try again."));
    } finally {
      setLoadingSeason(false);
    }
  };

  const detailOtt = bundle?.detail.ott ?? ott;
  const detailId = bundle?.detail.id ?? titleId;

  const { completedDownloadByContent, activeDownloadByContent, showActiveDownloads } =
    useMemo(() => {
      const completed = new Map<string, DownloadRecord>();
      const active = new Map<string, DownloadRecord>();
      const showActive: DownloadRecord[] = [];
      for (const d of downloads) {
        if (d.ott !== detailOtt) continue;
        if (d.status === "completed" && d.fileExists) {
          completed.set(d.contentId, d);
        } else if (
          d.status === "downloading" ||
          d.status === "queued" ||
          d.status === "paused"
        ) {
          if (!active.has(d.contentId)) {
            active.set(d.contentId, d);
          }
          if (d.titleId === detailId) {
            showActive.push(d);
          }
        }
      }
      return {
        completedDownloadByContent: completed,
        activeDownloadByContent: active,
        showActiveDownloads: showActive,
      };
    }, [downloads, detailOtt, detailId]);

  const requestCancelDownload = (dl: DownloadRecord) => {
    if (shouldConfirmDownloadCancel(dl.progress)) {
      const label = dl.epLabel ? `${dl.title} ${dl.epLabel}` : dl.title;
      setCancelConfirm({
        ids: [dl.id],
        title: `Cancel ${label}?`,
        description: `This download is ${Math.round(dl.progress)}% complete. Cancelling discards progress saved so far.`,
      });
    } else {
      onCancelDownload(dl.id);
    }
  };

  const requestCancelShowDownloads = (items: DownloadRecord[]) => {
    if (items.length === 0) return;
    if (shouldConfirmBatchCancel(items)) {
      const maxPct = Math.round(Math.max(...items.map((d) => d.progress)));
      setCancelConfirm({
        ids: items.map((d) => d.id),
        title:
          items.length === 1
            ? `Cancel ${items[0].title}${items[0].epLabel ? ` ${items[0].epLabel}` : ""}?`
            : `Cancel ${items.length} downloads?`,
        description: `Progress up to ${maxPct}% will be discarded.`,
      });
    } else {
      items.forEach((d) => onCancelDownload(d.id));
    }
  };

  const showDragRegion = isMac && !isWindowFullscreen;

  if (loading) {
    return (
      <div className="h-full overflow-hidden relative">
        <div
          data-tauri-drag-region={showDragRegion ? true : undefined}
          className="absolute top-0 inset-x-0 z-20 h-14 px-6 sm:px-8 flex items-center"
        >
          <button
            type="button"
            onClick={onBack}
            className="btn-press h-8.5 px-3 rounded-lg bg-[var(--surface-1)]/90 hover:bg-[#1a1a22] border border-white/[0.1] text-[13px] text-[var(--ink-primary)] inline-flex items-center gap-1.5 cursor-pointer"
          >
            <ArrowLeft className="h-3.5 w-3.5" />
            <span>Back</span>
          </button>
        </div>
        <div className="h-[440px] w-full skeleton-shimmer" />
        <div className="px-6 sm:px-8 pt-6 space-y-3">
          {[0, 1, 2].map((i) => (
            <div
              key={i}
              className="h-22 rounded-xl skeleton-shimmer border border-white/[0.05]"
            />
          ))}
        </div>
      </div>
    );
  }

  if (error || !bundle) {
    const friendlyError = mapFriendlyError(
      error,
      "Couldn't load this title right now. Try again.",
    );
    return (
      <div className="h-full overflow-y-auto">
        <div
          data-tauri-drag-region={showDragRegion ? true : undefined}
          className="sticky top-0 z-20 h-14 px-6 sm:px-8 flex items-center bg-[var(--canvas)] border-b border-[var(--hairline)]"
        >
          <button
            type="button"
            onClick={onBack}
            className="btn-press h-8.5 px-3.5 rounded-lg bg-white/[0.06] hover:bg-white/[0.11] text-[13px] text-[var(--ink-primary)] inline-flex items-center gap-1.5 cursor-pointer"
          >
            <ArrowLeft className="h-4 w-4" />
            <span>Back</span>
          </button>
        </div>
        <div className="px-6 sm:px-8 pt-8 max-w-lg">
          <div
            role="alert"
            className="p-5 rounded-xl bg-[var(--surface-1)] border border-white/[0.09] space-y-4"
          >
            <p className="text-[14px] text-[var(--ink-primary)] leading-relaxed">
              {friendlyError}
            </p>
            <div className="flex flex-wrap items-center gap-2">
              <button
                type="button"
                onClick={() => setReloadNonce((n) => n + 1)}
                className="btn-press h-9 px-4 rounded-lg bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] text-[13px] font-semibold cursor-pointer"
              >
                Try again
              </button>
              <button
                type="button"
                onClick={onBack}
                className="btn-press h-9 px-3.5 rounded-lg bg-white/[0.07] hover:bg-white/[0.12] text-[13px] font-medium text-[var(--ink-primary)] cursor-pointer"
              >
                Go back
              </button>
            </div>
            {error && error !== friendlyError && (
              <details className="pt-1 text-[12px] text-[var(--ink-muted)]">
                <summary className="cursor-pointer hover:text-[#c8c8d2] select-none">
                  Show details
                </summary>
                <p className="mt-2 break-all text-[var(--ink-secondary)]">{error}</p>
              </details>
            )}
          </div>
        </div>
      </div>
    );
  }

  const { detail, trackPref, skipRange } = bundle;
  const isAnime = isAnimeOtt(detail.ott);
  // VegaPlay only plays in its own page: no files, casting or mpv.
  const embeddedOnly = isVegaOtt(detail.ott);
  const canDownload = ffmpegAvailable && !embeddedOnly;
  const pinnedSource = isAnime ? resolveAnimePreferences(settings).provider : "auto";
  const animeSource = pinnedSource === "auto" ? undefined : pinnedSource;
  const activeSeason = findSeasonForSelection(detail.seasons, selectedSeasonId);
  const activeAudioEdition = resolveTitleAudioEdition({
    selectedSeasonId,
    titleAudioOverride,
    preferredAnimeAudio,
  });
  const seasonNum = activeSeason?.number ?? 1;
  const releasedEpisodes = getReleasedEpisodeCount(activeSeason, episodes);
  const isUnreleasedAnime =
    isAnime &&
    !loadingSeason &&
    episodes.length === 0 &&
    (activeSeason?.episodes ?? 0) === 0;

  const handleEpisodeJumpSubmit = async (e: FormEvent) => {
    e.preventDefault();
    if (!isAnime || !selectedSeasonId || jumpingEpisode) return;
    const validation = validateAnimeEpisodeJump(episodeJumpInput, releasedEpisodes);
    if (!validation.ok) {
      setEpisodeJumpError(validation.message);
      setEpisodeJumpStatus("");
      jumpInputRef.current?.focus();
      return;
    }

    setEpisodeJumpError(null);
    const alreadyLoaded = episodes.some((ep) => ep.num === validation.episodeNumber);
    if (alreadyLoaded) {
      setHighlightedEpisodeNum(validation.episodeNumber);
      setJumpScrollSeq((n) => n + 1);
      setEpisodeJumpStatus(`Showing episode ${validation.episodeNumber}`);
      return;
    }

    const reqId = ++seasonReqIdRef.current;
    setJumpingEpisode(true);
    try {
      const page = await api.getSeason(detail.ott, selectedSeasonId, validation.page);
      if (seasonReqIdRef.current !== reqId) return;
      const found = page.items.some((ep) => ep.num === validation.episodeNumber);
      if (!found) {
        setEpisodeJumpError(`Episode ${validation.episodeNumber} isn't released yet.`);
        setEpisodeJumpStatus("");
        jumpInputRef.current?.focus();
        return;
      }
      setEpisodes(page.items);
      setNextPage(page.nextPage);
      setLoadedMinPage(validation.page);
      setHighlightedEpisodeNum(validation.episodeNumber);
      setJumpScrollSeq((n) => n + 1);
      setEpisodeJumpStatus(`Showing episode ${validation.episodeNumber}`);
    } catch (err) {
      if (seasonReqIdRef.current === reqId) {
        setEpisodeJumpError(
          mapFriendlyError(
            err,
            `Couldn't load episode ${validation.episodeNumber}. Try again.`,
          ),
        );
        setEpisodeJumpStatus("");
      }
    } finally {
      if (seasonReqIdRef.current === reqId) {
        setJumpingEpisode(false);
      }
    }
  };

  const handleSelectSeasonRelease = (season: Season) => {
    const nextId = isAnime
      ? resolveSeasonEditionId(season, activeAudioEdition, detail.ott)
      : season.id;
    void handleSelectSeason(nextId);
  };

  const fetchAllSeasonEpisodes = async (s: Season): Promise<Episode[]> => {
    let items: Episode[] = [];
    let pageNum: number | null = 1;
    if (s.id === selectedSeasonId && episodes.length > 0) {
      items = [...episodes];
      pageNum = nextPage;
    }
    while (pageNum !== null) {
      const page = await api.getSeason(detail.ott, s.id, pageNum);
      items.push(...page.items);
      pageNum = page.nextPage;
    }
    // Deduplicate by id in case of overlapping pagination
    const seen = new Set<string>();
    return items.filter((ep) => {
      if (seen.has(ep.id)) return false;
      seen.add(ep.id);
      return true;
    });
  };

  const openSingleDownloadPicker = (req: DownloadItemReq, subtitle: string) => {
    setPickerBatchLabel(null);
    setPickerTarget({
      title: req.title,
      subtitle,
      items: [req],
    });
  };

  const handleDownloadSeason = async () => {
    if (!activeSeason || queueingBulk) return;
    setQueueingBulk("season");
    try {
      // Long-running anime can have over a thousand episodes, so save the loaded range.
      const allEps = isAnime ? episodes : await fetchAllSeasonEpisodes(activeSeason);
      const reqs: DownloadItemReq[] = allEps
        .filter(
          (ep) =>
            !completedDownloadByContent.has(ep.id) &&
            !activeDownloadByContent.has(ep.id),
        )
        .map((ep, idx) => ({
          ott: detail.ott,
          titleId: detail.id,
          contentId: ep.id,
          title: detail.title,
          epLabel: `S${activeSeason.number} E${ep.num || idx + 1}`,
          poster: ep.still || detail.poster,
          durationHintSec: parseRuntimeSeconds(ep.runtime),
          provider: animeSource,
        }));
      if (reqs.length === 0) {
        onEnqueueDownloadBatch([], activeSeason.label);
        return;
      }
      setPickerBatchLabel(activeSeason.label);
      setPickerTarget({
        title: isAnime ? "Download episodes" : `Download ${activeSeason.label}`,
        subtitle: `${detail.title} · ${reqs.length} ${reqs.length === 1 ? "episode" : "episodes"}`,
        items: reqs,
        });
    } catch (e) {
      onToast(mapFriendlyError(e, "Couldn't prepare this season download. Try again."));
    } finally {
      setQueueingBulk(null);
    }
  };

  const handleDownloadEntireShow = async () => {
    if (detail.seasons.length === 0 || queueingBulk) return;
    setQueueingBulk("show");
    try {
      const perSeason = await Promise.all(
        detail.seasons.map(async (s) => ({
          season: s,
          eps: await fetchAllSeasonEpisodes(s),
        })),
      );
      const reqs: DownloadItemReq[] = [];
      for (const { season, eps } of perSeason) {
        eps.forEach((ep, idx) => {
          if (
            completedDownloadByContent.has(ep.id) ||
            activeDownloadByContent.has(ep.id)
          ) {
            return;
          }
          reqs.push({
            ott: detail.ott,
            titleId: detail.id,
            contentId: ep.id,
            title: detail.title,
            epLabel: `S${season.number} E${ep.num || idx + 1}`,
            poster: ep.still || detail.poster,
            durationHintSec: parseRuntimeSeconds(ep.runtime),
          });
        });
      }
      if (reqs.length === 0) {
        onEnqueueDownloadBatch([], detail.title);
        return;
      }
      setPickerBatchLabel(detail.title);
      setPickerTarget({
        title: "Download all episodes",
        subtitle: `${detail.title} · ${reqs.length} ${reqs.length === 1 ? "episode" : "episodes"}`,
        items: reqs,
        });
    } catch (e) {
      onToast(mapFriendlyError(e, "Couldn't prepare downloads. Try again."));
    } finally {
      setQueueingBulk(null);
    }
  };

  const handleConfirmDownloadPicker = (
    choice: DownloadChoice,
    items: DownloadItemReq[],
  ) => {
    const label = pickerBatchLabel;
    setPickerTarget(null);
    setPickerBatchLabel(null);
    const enriched = applyDownloadChoice(items, choice);
    if (label !== null || enriched.length > 1) {
      onEnqueueDownloadBatch(enriched, label ?? detail.title);
    } else if (enriched[0]) {
      onEnqueueDownload(enriched[0]);
    }
  };

  const buildEpisodeTarget = (idx: number): ActivePlaybackTarget => {
    const ep = episodes[idx];
    const next = episodes[idx + 1];
    const prog = progressMap[ep.id];
    const epCompleted = prog ? isWatchProgressCompleted(prog) : false;
    const { positionMs } = prog ? resolveWatchProgressMs(prog) : { positionMs: 0 };
    const epLabel = `S${seasonNum} E${ep.num || idx + 1}`;
    const offlineDl = completedDownloadByContent.get(ep.id);
    return {
      ott: detail.ott,
      titleId: detail.id,
      contentId: ep.id,
      seasonId: selectedSeasonId,
      title: detail.title,
      epLabel,
      epTitle: ep.title,
      poster: detail.poster,
      backdrop: ep.still || detail.backdrop,
      startSec: prog && !epCompleted ? positionMs / 1000 : 0,
      offlineDownloadId: offlineDl?.id,
      nextEpisode: next
        ? {
            contentId: next.id,
            seasonId: selectedSeasonId,
            epLabel: `S${seasonNum} E${next.num || idx + 2}`,
            epTitle: next.title,
          }
        : undefined,
      trackPref,
      skipRange,
    };
  };

  const primaryTarget = (): ActivePlaybackTarget => {
    if (detail.type === "series" && seriesCta) {
      const matchedIdx = episodes.findIndex((ep) => ep.id === seriesCta.contentId);
      const next = matchedIdx >= 0 ? episodes[matchedIdx + 1] : undefined;
      const offlineDl = completedDownloadByContent.get(seriesCta.contentId);
      return {
        ott: detail.ott,
        titleId: detail.id,
        contentId: seriesCta.contentId,
        seasonId: seriesCta.seasonId || selectedSeasonId,
        title: detail.title,
        epLabel: `S${seriesCta.seasonNum} E${seriesCta.episodeNum}`,
        epTitle: seriesCta.episodeTitle,
        poster: detail.poster,
        backdrop: seriesCta.stillUrl || detail.backdrop,
        startSec: seriesCta.startPositionMs / 1000,
        offlineDownloadId: offlineDl?.id,
        nextEpisode: next
          ? {
              contentId: next.id,
              seasonId: seriesCta.seasonId || selectedSeasonId,
              epLabel: `S${seriesCta.seasonNum} E${next.num || matchedIdx + 2}`,
              epTitle: next.title,
            }
          : undefined,
        trackPref,
        skipRange,
      };
    }

    if (detail.type === "series" && episodes.length > 0) {
      let resumeIdx = 0;
      let latestTs = 0;
      episodes.forEach((ep, idx) => {
        const p = progressMap[ep.id];
        if (p && p.updatedAt > latestTs) {
          latestTs = p.updatedAt;
          resumeIdx =
            isWatchProgressCompleted(p) && idx + 1 < episodes.length ? idx + 1 : idx;
        }
      });
      return buildEpisodeTarget(resumeIdx);
    }

    const movieProg = progressMap[detail.id];
    const movieCompleted = movieProg ? isWatchProgressCompleted(movieProg) : false;
    const { positionMs } = movieProg
      ? resolveWatchProgressMs(movieProg)
      : { positionMs: 0 };
    const offlineDl = completedDownloadByContent.get(detail.id);
    return {
      ott: detail.ott,
      titleId: detail.id,
      contentId: detail.id,
      seasonId: "",
      title: detail.title,
      epLabel: "",
      epTitle: "",
      poster: detail.poster,
      backdrop: detail.backdrop,
      startSec: movieProg && !movieCompleted ? positionMs / 1000 : 0,
      offlineDownloadId: offlineDl?.id,
      trackPref,
      skipRange,
    };
  };

  const target = primaryTarget();
  const primaryOffline = Boolean(target.offlineDownloadId);
  const primaryAudioTag = isAnime
    ? getAnimeAudioLabel(
        titleAudioOverride ??
          getAnimeAudioFromIds(target.contentId, target.seasonId) ??
          activeAudioEdition,
        true,
      )
    : "";
  const baseCtaLabel =
    detail.type === "series" && seriesCta
      ? seriesCta.label
      : target.startSec > 5
        ? `Resume ${target.epLabel ? target.epLabel + " · " : ""}${formatTime(target.startSec)}`
        : detail.type === "series" && target.epLabel
          ? `Play ${target.epLabel}`
          : "Play";
  const primaryCtaLabel = isUnreleasedAnime
    ? "Not yet aired"
    : primaryAudioTag
      ? `${baseCtaLabel} · ${primaryAudioTag}`
      : baseCtaLabel;

  const handleToggleWatchlist = async () => {
    try {
      const added = await api.toggleWatchlist({
        ott: detail.ott,
        titleId: detail.id,
        kind: detail.type,
        title: detail.title,
        year: detail.year,
        poster: detail.poster,
        backdrop: detail.backdrop,
        addedAt: 0,
      });
      setInWatchlist(added);
      onWatchlistChanged(added);
    } catch (e) {
      onToast(mapFriendlyError(e, "Couldn't update Watchlist. Try again."));
    }
  };

  const handleToggleEpisodeWatched = async (ep: Episode, idx: number) => {
    const existing = progressMap[ep.id];
    const nextCompleted = !(existing ? isWatchProgressCompleted(existing) : false);
    const dur = existing?.durationSec || parseRuntimeSeconds(ep.runtime);
    const pos = nextCompleted ? dur : 0;
    const updated: WatchProgress = {
      ott: detail.ott,
      contentId: ep.id,
      titleId: detail.id,
      seasonId: selectedSeasonId,
      title: detail.title,
      epLabel: `S${seasonNum} E${ep.num || idx + 1}`,
      epTitle: ep.title,
      poster: detail.poster,
      backdrop: ep.still || detail.backdrop,
      positionSec: pos,
      durationSec: dur,
      positionMs: Math.round(pos * 1000),
      durationMs: Math.round(dur * 1000),
      completed: nextCompleted,
      updatedAt: Math.floor(Date.now() / 1000),
    };
    setProgressMap((prev) => ({ ...prev, [ep.id]: updated }));
    await saveProgress(updated).catch(() => {});
    onProgressChanged();
  };

  const currentDetailKey = `${detail.ott}:${detail.id}`;
  const meta = metaState && metaState.key === currentDetailKey ? metaState.data : null;
  const displayGenres = meta?.genres.length ? meta.genres : detail.genres;
  const displayMoreDetails = filterNonImdbDetailFacts(detail.moreDetails);
  const displayCast: TitleCastMember[] =
    fetchedCast.length > 0
      ? fetchedCast
      : meta && meta.cast.length > 0
        ? meta.cast.map((c) => ({
            name: c.name,
            photo: c.profile,
            character: c.character || null,
          }))
        : [];
  const scoreBadge = resolveTitleScoreBadge({
    type: detail.type,
    ott: detail.ott,
    providerImdbRating: detail.imdbRating,
    providerMoreDetails: detail.moreDetails,
    fetchedTitleImdbRating: fetchedTitleImdb,
    tmdbRating: meta?.rating ?? null,
  });

  const isPlayingThisOnTv =
    Boolean(activeTv && tvReachable) &&
    isCastStatusActive(activeCastStatus.state) &&
    activeCastStatus.ott === detail.ott &&
    (activeCastStatus.contentId === target.contentId ||
      activeCastStatus.titleId === detail.id);
  const isCastingThis = castingContentId === target.contentId;

  const sectionOrder = getDetailSectionOrder(detail.type);

  const animeSubDubToggle = isAnime ? (
    <div
      role="group"
      aria-label="Audio edition for this title"
      className="inline-flex items-center p-0.5 rounded-lg bg-[var(--surface-1)] border border-white/[0.08]"
    >
      {(["sub", "dub"] as const).map((edition) => {
        const active = activeAudioEdition === edition;
        return (
          <button
            key={edition}
            type="button"
            aria-pressed={active}
            onClick={() => handleSwitchTitleAudio(edition)}
            className={`btn-press h-6.5 px-2.5 rounded-md text-[12px] font-medium cursor-pointer transition-colors ${
              active
                ? "bg-white/[0.14] text-[var(--ink-primary)]"
                : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
            }`}
          >
            {edition === "sub" ? "Sub" : "Dub"}
          </button>
        );
      })}
    </div>
  ) : null;

  const metadataFacts = [
    ...(detail.year ? [detail.year] : []),
    ...(detail.rating ? [detail.rating] : []),
    ...(detail.runtime ? [detail.runtime] : []),
    ...(detail.quality ? [detail.quality] : []),
  ];

  const sections: Record<DetailSectionId, React.ReactNode> = {
    cast: <CastStrip key="cast" cast={displayCast} proxyBaseUrl={proxyBaseUrl} />,
    similar: (
      <MoreLikeThisSection
        key="similar"
        detail={detail}
        proxyBaseUrl={proxyBaseUrl}
        smartEnabled={settings.smartRecommendations}
        defaultPersonalize={settings.personalizeRecommendations}
        onOpenTitle={onOpenTitle}
        onToast={onToast}
      />
    ),
    episodes:
      detail.type === "series" ? (
        <section key="episodes" className="space-y-4">
          <div className="space-y-2 border-b border-[var(--hairline)] pb-3">
            <div className="flex flex-wrap items-center justify-between gap-4">
              <div className="flex items-center gap-2.5">
                <h2 className="font-display text-[18px] font-semibold text-[var(--ink-primary)]">
                  Episodes
                </h2>
                <span className="tabular-nums text-[13px] text-[var(--ink-muted)]">
                  {isAnime && releasedEpisodes > 0 ? releasedEpisodes : episodes.length}
                </span>
                {loadingSeason && episodes.length > 0 && (
                  <span
                    role="status"
                    aria-live="polite"
                    className="inline-flex items-center gap-1.5 text-[12px] text-[var(--ink-secondary)]"
                  >
                    <Loader2 className="h-3 w-3 animate-spin" />
                    <span>Loading…</span>
                  </span>
                )}
              </div>

              <div className="flex flex-wrap items-center gap-2.5">
                {animeSubDubToggle}

                {isAnime && releasedEpisodes > 1 && (
                  <form
                    onSubmit={(e) => void handleEpisodeJumpSubmit(e)}
                    noValidate
                    className="inline-flex items-center gap-1.5"
                  >
                    <label htmlFor={jumpInputId} className="sr-only">
                      Jump to episode number
                    </label>
                    <input
                      ref={jumpInputRef}
                      id={jumpInputId}
                      type="text"
                      inputMode="numeric"
                      pattern="[0-9]*"
                      autoComplete="off"
                      enterKeyHint="go"
                      value={episodeJumpInput}
                      onChange={(e) => {
                        setEpisodeJumpInput(e.target.value);
                        if (episodeJumpError) setEpisodeJumpError(null);
                      }}
                      placeholder={`Ep 1–${releasedEpisodes}`}
                      aria-label={`Jump to episode number, 1 to ${releasedEpisodes}`}
                      aria-invalid={Boolean(episodeJumpError)}
                      aria-describedby={episodeJumpError ? jumpErrorId : undefined}
                      className={`h-8 w-[124px] px-2.5 rounded-lg bg-[var(--surface-1)] border tabular-nums text-[12px] text-[var(--ink-primary)] placeholder:text-[#6e6e7c] focus:outline-none focus-visible:ring-2 focus-visible:ring-[var(--accent)]/60 ${
                        episodeJumpError
                          ? "border-rose-400/60"
                          : "border-white/[0.09] focus:border-white/[0.2]"
                      }`}
                    />
                    <button
                      type="submit"
                      disabled={jumpingEpisode || loadingSeason}
                      aria-label="Jump to episode"
                      className="btn-press h-8 px-3 rounded-lg bg-[#18181f] hover:bg-[#22222c] border border-white/[0.1] text-[12px] font-medium text-[var(--ink-primary)] inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
                    >
                      {jumpingEpisode && <Loader2 className="h-3 w-3 animate-spin" />}
                      <span>Jump</span>
                    </button>
                  </form>
                )}

                {canDownload && (isAnime ? episodes.length > 1 : detail.seasons.length > 1) && activeSeason && (
                  <button
                    type="button"
                    disabled={queueingBulk !== null || loadingSeason}
                    onClick={handleDownloadSeason}
                    className="btn-press h-8 px-3 rounded-lg bg-[var(--surface-1)] hover:bg-[#1a1a22] border border-white/[0.08] text-[12px] font-medium text-[#d4d4dc] inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
                  >
                    {queueingBulk === "season" ? (
                      <Loader2 className="h-3.5 w-3.5 animate-spin" />
                    ) : (
                      <Download className="h-3.5 w-3.5" />
                    )}
                    <span>
                      {queueingBulk === "season"
                        ? "Preparing…"
                        : isAnime
                          ? `Download episodes ${episodes[0].num}–${episodes[episodes.length - 1].num}`
                          : `Download ${activeSeason.label}`}
                    </span>
                  </button>
                )}

                {detail.seasons.length > 5 ? (
                  <Select
                    ariaLabel="Select season"
                    value={activeSeason?.id ?? selectedSeasonId}
                    onChange={(id) => {
                      const matched = detail.seasons.find((s) => s.id === id);
                      if (matched) handleSelectSeasonRelease(matched);
                      else void handleSelectSeason(id);
                    }}
                    minWidth={172}
                    options={detail.seasons.map((s) => ({
                      value: s.id,
                      label: s.label,
                      hint: s.episodes > 0 ? `${s.episodes} eps` : undefined,
                    }))}
                  />
                ) : detail.seasons.length > 0 ? (
                  <div className="flex flex-wrap items-center gap-1.5">
                    {detail.seasons.map((s) => {
                      const active = activeSeason?.id === s.id;
                      return (
                        <button
                          key={s.id}
                          type="button"
                          onClick={() => handleSelectSeasonRelease(s)}
                          className={`btn-press h-7.5 px-3 rounded-md text-[13px] font-medium cursor-pointer ${
                            active
                              ? "bg-white/[0.14] border border-white/[0.22] text-[var(--ink-primary)]"
                              : "bg-[var(--surface-1)] border border-[var(--hairline)] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
                          }`}
                        >
                          {s.label}
                          {s.episodes > 0 ? ` · ${s.episodes}` : ""}
                        </button>
                      );
                    })}
                  </div>
                ) : null}
              </div>
            </div>

            {episodeJumpError && (
              <p id={jumpErrorId} role="alert" className="text-[12px] text-rose-300">
                {episodeJumpError}
              </p>
            )}
            <span className="sr-only" role="status" aria-live="polite">
              {episodeJumpStatus}
            </span>
          </div>

          {loadedMinPage > 1 && episodes.length > 0 && (
            <div className="flex flex-wrap items-center justify-between gap-2 px-3.5 py-2 rounded-lg bg-[var(--surface-1)] border border-[var(--hairline)] text-[12px] text-[var(--ink-secondary)]">
              <span className="tabular-nums">
                Showing episodes {episodes[0].num}–{episodes[episodes.length - 1].num}
                {releasedEpisodes > 0 ? ` of ${releasedEpisodes}` : ""}
              </span>
              <div className="flex items-center gap-2">
                <button
                  type="button"
                  disabled={loadingSeason || jumpingEpisode}
                  onClick={() => void handleLoadEarlierEpisodes()}
                  className="btn-press h-7 px-2.5 rounded-md bg-white/[0.07] hover:bg-white/[0.12] text-[var(--ink-primary)] font-medium cursor-pointer disabled:opacity-50"
                >
                  Load earlier
                </button>
                <button
                  type="button"
                  disabled={loadingSeason || jumpingEpisode}
                  onClick={() => void handleSelectSeason(selectedSeasonId)}
                  className="btn-press h-7 px-2.5 rounded-md bg-white/[0.05] hover:bg-white/[0.1] text-[#c8c8d2] font-medium cursor-pointer disabled:opacity-50"
                >
                  Back to Ep 1
                </button>
              </div>
            </div>
          )}

          {loadingSeason && episodes.length === 0 ? (
            <div className="space-y-2.5" aria-busy="true" aria-label="Loading episodes">
              {[0, 1, 2, 3].map((i) => (
                <div
                  key={i}
                  className="h-24 rounded-xl skeleton-shimmer border border-white/[0.05]"
                />
              ))}
            </div>
          ) : episodes.length === 0 ? (
            <div className="rounded-xl bg-[var(--surface-1)] border border-[var(--hairline)] px-5 py-10 text-center space-y-1.5">
              <p className="text-[14px] font-medium text-[var(--ink-primary)]">
                {isUnreleasedAnime ? "Not yet aired" : "No episodes available"}
              </p>
              <p className="text-[13px] text-[var(--ink-secondary)]">
                {isUnreleasedAnime
                  ? "Episodes will appear here once this release starts airing."
                  : "No episodes were returned for this season yet."}
              </p>
            </div>
          ) : (
            <div
              aria-busy={loadingSeason || undefined}
              inert={loadingSeason || undefined}
              className={`divide-y divide-white/[0.06] rounded-xl bg-[var(--surface-1)] border border-[var(--hairline)] overflow-visible transition-opacity duration-150 ${
                loadingSeason ? "opacity-45 pointer-events-none select-none" : "opacity-100"
              }`}
            >
              {episodes.map((ep, idx) => {
                const epNum = ep.num || idx + 1;
                const epProg = progressMap[ep.id];
                const pct =
                  epProg && epProg.durationSec > 0
                    ? Math.min(100, (epProg.positionSec / epProg.durationSec) * 100)
                    : 0;
                const epTarget = buildEpisodeTarget(idx);
                const isHighlighted = highlightedEpisodeNum === epNum;
                const epPlayingOnTv =
                  Boolean(activeTv && tvReachable) &&
                  isCastStatusActive(activeCastStatus.state) &&
                  activeCastStatus.contentId === ep.id;
                const epCasting = castingContentId === ep.id;
                const epMenuOpen = openEpisodeMenuId === ep.id;
                const tvActionLabel =
                  epPlayingOnTv && activeTv
                    ? `On ${activeTv.name} · Remote`
                    : epCasting
                      ? "Sending to TV…"
                      : activeTv
                        ? `Play on ${activeTv.name}`
                        : "Play on TV";

                return (
                  <div
                    key={ep.id}
                    ref={(el) => {
                      if (el) episodeRowRefs.current.set(epNum, el);
                      else episodeRowRefs.current.delete(epNum);
                    }}
                    data-episode-num={epNum}
                    className={`relative flex flex-wrap sm:flex-nowrap items-center gap-3 sm:gap-4 p-3.5 transition-colors first:rounded-t-xl last:rounded-b-xl ${
                      epMenuOpen ? "z-20" : "z-0"
                    } ${
                      isHighlighted
                        ? "bg-[var(--accent)]/[0.09] ring-1 ring-inset ring-[var(--accent)]/45"
                        : "hover:bg-white/[0.025]"
                    }`}
                  >
                    <button
                      type="button"
                      onClick={() => onPlay(epTarget, false)}
                      aria-label={`Play ${epTarget.epLabel}${ep.title ? ` ${ep.title}` : ""}`}
                      className="card-tile relative w-32 sm:w-[176px] aspect-video shrink-0 rounded-lg overflow-hidden border border-white/[0.08] cursor-pointer"
                    >
                      <MediaImage
                        proxyBaseUrl={proxyBaseUrl}
                        src={ep.still || detail.backdrop}
                        alt={ep.title}
                        fallbackLabel={`E${epNum}`}
                      />
                      <div className="card-overlay absolute inset-0 bg-black/40 flex items-center justify-center">
                        <span className="card-overlay-pill h-9 w-9 rounded-full bg-[var(--ink-primary)] text-[var(--canvas)] flex items-center justify-center">
                          <Play className="h-3.5 w-3.5 fill-current translate-x-[1px]" />
                        </span>
                      </div>
                      {pct > 0 && (
                        <div className="absolute bottom-0 inset-x-0 h-[2.5px] bg-white/20 overflow-hidden">
                          <div
                            className="h-full w-full bg-[var(--accent)] origin-left"
                            style={{ transform: `scaleX(${pct / 100})` }}
                          />
                        </div>
                      )}
                    </button>

                    <button
                      ref={(el) => {
                        if (el) episodeActionRefs.current.set(epNum, el);
                        else episodeActionRefs.current.delete(epNum);
                      }}
                      type="button"
                      onClick={() => onPlay(epTarget, false)}
                      className="flex-1 min-w-0 text-left space-y-1 cursor-pointer rounded-md focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--accent)]/60"
                    >
                      <div className="flex items-center gap-2 min-w-0">
                        <span className="tabular-nums text-[12px] text-[var(--ink-secondary)] shrink-0">
                          E{String(epNum).padStart(2, "0")}
                        </span>
                        <span className="text-[14px] font-medium text-[var(--ink-primary)] truncate">
                          {ep.title || `Episode ${epNum}`}
                        </span>
                        {epProg?.completed && (
                          <span className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded text-[11px] bg-emerald-500/15 text-emerald-300 shrink-0">
                            <Check className="h-3 w-3" />
                            Watched
                          </span>
                        )}
                        {epTarget.offlineDownloadId && (
                          <span className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded text-[11px] bg-white/[0.08] text-[#d4d4dc] shrink-0">
                            <HardDrive className="h-2.5 w-2.5" />
                            Downloaded
                          </span>
                        )}
                      </div>
                      {ep.desc && (
                        <p className="text-[13px] leading-relaxed text-[var(--ink-secondary)] line-clamp-2 max-w-[72ch]">
                          {ep.desc}
                        </p>
                      )}
                    </button>

                    <div className="flex items-center gap-1.5 shrink-0 sm:ml-auto">
                      {ep.runtime && (
                        <span className="tabular-nums text-[12px] text-[var(--ink-muted)] mr-2">
                          {ep.runtime}
                        </span>
                      )}
                      <button
                        type="button"
                        title={epProg?.completed ? "Mark as unwatched" : "Mark as watched"}
                        aria-label={
                          epProg?.completed
                            ? `Mark ${epTarget.epLabel} as unwatched`
                            : `Mark ${epTarget.epLabel} as watched`
                        }
                        onClick={() => handleToggleEpisodeWatched(ep, idx)}
                        className="btn-press h-8 w-8 rounded-lg hover:bg-white/[0.08] text-[var(--ink-muted)] hover:text-emerald-300 flex items-center justify-center cursor-pointer"
                      >
                        {epProg?.completed ? (
                          <CheckCircle2 className="h-4 w-4 text-emerald-400" />
                        ) : (
                          <Circle className="h-4 w-4" />
                        )}
                      </button>

                      {canDownload &&
                        !epTarget.offlineDownloadId &&
                        (() => {
                          const epDl = activeDownloadByContent.get(ep.id);
                          if (epDl) {
                            const isPaused = epDl.status === "paused";
                            const epPct = Math.round(epDl.progress);
                            return (
                              <div className="relative h-8 rounded-lg bg-[var(--surface-inset)] border border-white/[0.1] overflow-hidden inline-flex items-center">
                                <div
                                  className="absolute inset-0 bg-[var(--accent)]/20 pointer-events-none origin-left transition-transform duration-200 ease-out"
                                  style={{
                                    transform: `scaleX(${Math.max(0.04, epPct / 100)})`,
                                  }}
                                />
                                <div className="relative flex items-center gap-1 pl-2.5 pr-1">
                                  <span className="tabular-nums text-[11px] text-[var(--ink-primary)] min-w-[48px]">
                                    {isPaused
                                      ? "Paused"
                                      : epDl.status === "queued"
                                        ? "Queued"
                                        : epPct >= 96
                                          ? "Finishing…"
                                          : `${epPct}%`}
                                  </span>
                                  <button
                                    type="button"
                                    title={isPaused ? "Resume download" : "Pause download"}
                                    aria-label={
                                      isPaused
                                        ? `Resume ${epTarget.epLabel} download`
                                        : `Pause ${epTarget.epLabel} download`
                                    }
                                    onClick={() =>
                                      isPaused
                                        ? onResumeDownload(epDl.id)
                                        : onPauseDownload(epDl.id)
                                    }
                                    className="btn-press h-6 w-6 rounded hover:bg-white/[0.12] text-[var(--ink-primary)] flex items-center justify-center cursor-pointer"
                                  >
                                    {isPaused ? (
                                      <Play className="h-3 w-3 fill-current translate-x-[0.5px]" />
                                    ) : (
                                      <Pause className="h-3 w-3 fill-current" />
                                    )}
                                  </button>
                                  <button
                                    type="button"
                                    title="Cancel download"
                                    aria-label={`Cancel ${epTarget.epLabel} download`}
                                    onClick={() => requestCancelDownload(epDl)}
                                    className="btn-press h-6 w-6 rounded hover:bg-rose-500/25 text-[var(--ink-secondary)] hover:text-rose-200 flex items-center justify-center cursor-pointer"
                                  >
                                    <X className="h-3 w-3" />
                                  </button>
                                </div>
                              </div>
                            );
                          }
                          return (
                            <button
                              type="button"
                              title="Download episode"
                              aria-label={`Download ${epTarget.epLabel}`}
                              onClick={() =>
                                openSingleDownloadPicker(
                                  {
                                    ott: detail.ott,
                                    titleId: detail.id,
                                    contentId: ep.id,
                                    title: detail.title,
                                    epLabel: epTarget.epLabel,
                                    poster: ep.still || detail.poster,
                                    durationHintSec: parseRuntimeSeconds(ep.runtime),
                                    provider: animeSource,
                                  },
                                  `${epTarget.epLabel}${ep.title ? ` · ${ep.title}` : ""}`,
                                )
                              }
                              className="btn-press h-8 w-8 rounded-lg hover:bg-white/[0.08] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] flex items-center justify-center cursor-pointer"
                            >
                              <Download className="h-3.5 w-3.5" />
                            </button>
                          );
                        })()}

                      {!embeddedOnly && <div className="relative">
                        <button
                          ref={(el) => {
                            if (el) episodeMenuTriggerRefs.current.set(ep.id, el);
                            else episodeMenuTriggerRefs.current.delete(ep.id);
                          }}
                          type="button"
                          aria-haspopup="menu"
                          aria-expanded={epMenuOpen}
                          aria-label={`More actions for ${epTarget.epLabel}`}
                          onClick={() =>
                            setOpenEpisodeMenuId((curr) =>
                              curr === ep.id ? null : ep.id,
                            )
                          }
                          className={`btn-press h-8 w-8 rounded-lg flex items-center justify-center cursor-pointer relative ${
                            epPlayingOnTv
                              ? "bg-[var(--accent)]/18 border border-[var(--accent)]/40 text-[var(--accent)]"
                              : "hover:bg-white/[0.08] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
                          }`}
                        >
                          {epCasting ? (
                            <Loader2 className="h-3.5 w-3.5 animate-spin text-[var(--accent)]" />
                          ) : (
                            <MoreHorizontal className="h-4 w-4" />
                          )}
                        </button>
                        <OverflowMenu
                          open={epMenuOpen}
                          onClose={() => setOpenEpisodeMenuId(null)}
                          triggerRef={{
                            get current() {
                              return episodeMenuTriggerRefs.current.get(ep.id) ?? null;
                            },
                          }}
                          ariaLabel={`Actions for ${epTarget.epLabel}`}
                        >
                          <button
                            type="button"
                            role="menuitem"
                            disabled={epCasting}
                            onClick={() => {
                              setOpenEpisodeMenuId(null);
                              if (epPlayingOnTv) onOpenTvRemote();
                              else onCastToTv(epTarget);
                            }}
                            className="w-full px-3 py-2 rounded-lg text-[13px] text-[var(--ink-primary)] hover:bg-white/[0.08] flex items-center gap-2.5 text-left cursor-pointer disabled:opacity-60"
                          >
                            <Tv
                              className={`h-3.5 w-3.5 shrink-0 ${
                                epPlayingOnTv || (activeTv && tvReachable)
                                  ? "text-[var(--accent)]"
                                  : "text-[var(--ink-secondary)]"
                              }`}
                            />
                            <span className="truncate">{tvActionLabel}</span>
                          </button>
                          {mpvAvailable && (
                            <button
                              type="button"
                              role="menuitem"
                              onClick={() => {
                                setOpenEpisodeMenuId(null);
                                onPlay(epTarget, true);
                              }}
                              className="w-full px-3 py-2 rounded-lg text-[13px] text-[var(--ink-primary)] hover:bg-white/[0.08] flex items-center gap-2.5 text-left cursor-pointer"
                            >
                              <ExternalLink className="h-3.5 w-3.5 shrink-0 text-[var(--ink-secondary)]" />
                              <span>Open in mpv</span>
                            </button>
                          )}
                        </OverflowMenu>
                      </div>}
                    </div>
                  </div>
                );
              })}
            </div>
          )}

          {nextPage && (
            <div>
              <button
                type="button"
                onClick={handleLoadMoreEpisodes}
                disabled={loadingSeason}
                className="btn-press h-9 px-4 rounded-lg bg-[var(--surface-1)] hover:bg-[#18181f] border border-white/[0.08] text-[13px] font-medium text-[var(--ink-primary)] cursor-pointer disabled:opacity-50"
              >
                {loadingSeason ? "Loading…" : "Load more episodes"}
              </button>
            </div>
          )}
        </section>
      ) : null,
  };

  return (
    <div
      ref={scrollContainerRef}
      onScroll={(e) => {
        const nextSolid = isHeaderScrolled(e.currentTarget.scrollTop);
        if (nextSolid !== headerSolid) setHeaderSolid(nextSolid);
      }}
      className="h-full overflow-y-auto pb-20"
    >
      <div
        data-tauri-drag-region={showDragRegion ? true : undefined}
        className={`sticky top-0 z-30 h-14 px-6 sm:px-8 flex items-center gap-3 transition-colors duration-150 ${
          headerSolid
            ? "bg-[var(--canvas)] border-b border-white/[0.08]"
            : "bg-gradient-to-b from-[var(--canvas)]/88 via-[var(--canvas)]/45 to-transparent border-b border-transparent"
        }`}
      >
        <button
          type="button"
          onClick={onBack}
          className="btn-press h-8.5 px-3 rounded-lg bg-[var(--surface-1)]/90 hover:bg-[#1a1a22] border border-white/[0.1] text-[13px] text-[var(--ink-primary)] inline-flex items-center gap-1.5 cursor-pointer shrink-0"
        >
          <ArrowLeft className="h-3.5 w-3.5" />
          <span>Back</span>
        </button>
        <span
          className={`font-display text-[15px] font-semibold text-[var(--ink-primary)] truncate transition-opacity duration-150 ${
            headerSolid ? "opacity-100" : "opacity-0 pointer-events-none"
          }`}
        >
          {detail.title}
        </span>
      </div>

      {/* Full-bleed theatrical backdrop */}
      <div className="hero-spotlight relative -mt-14 pt-14 min-h-[460px] flex flex-col justify-end overflow-visible">
        <div className="absolute inset-0 overflow-hidden pointer-events-none">
          {detail.backdrop && (
            <img
              src={proxyImg(proxyBaseUrl, detail.backdrop)}
              alt=""
              decoding="async"
              className="animate-hero-img absolute inset-0 w-full h-full object-cover object-[50%_18%]"
            />
          )}
          <div className="absolute inset-0 bg-gradient-to-r from-[var(--canvas)] via-[var(--canvas)]/80 to-[var(--canvas)]/20" />
          <div className="absolute inset-0 bg-gradient-to-t from-[var(--canvas)] via-[var(--canvas)]/30 to-[var(--canvas)]/45" />
        </div>

        <div className="relative z-10 px-6 sm:px-8 pb-8 pt-20 grid grid-cols-1 xl:grid-cols-[minmax(0,1fr)_310px] gap-8 items-end">
          <div className="space-y-4 min-w-0">
            <div className="flex flex-wrap items-center gap-2 text-[13px] text-[#c8c8d2]">
              <OttBadge ott={detail.ott} />
              {metadataFacts.map((fact) => (
                <span key={fact} className="inline-flex items-center gap-2 tabular-nums">
                  <span aria-hidden="true" className="text-[var(--ink-muted)]">·</span>
                  <span>{fact}</span>
                </span>
              ))}
              {scoreBadge && (
                <span
                  aria-label={scoreBadge.ariaLabel}
                  className="inline-flex items-center gap-1 text-[var(--accent)] tabular-nums"
                >
                  <span aria-hidden="true" className="text-[var(--ink-muted)] mr-1">·</span>
                  <Star className="h-3.5 w-3.5 fill-current" aria-hidden="true" />
                  <span>{scoreBadge.text}</span>
                </span>
              )}
            </div>

            <h1 className="font-display text-[38px] leading-[1.06] font-semibold text-[var(--ink-primary)]">
              {detail.title}
            </h1>

            {meta?.tagline && (
              <p className="text-[14px] italic text-[var(--ink-secondary)]">{meta.tagline}</p>
            )}

            {detail.desc && (
              <p className="text-[14px] leading-[1.6] text-[#c8c8d2] max-w-[66ch]">
                {detail.desc}
              </p>
            )}

            <GenrePills genres={displayGenres} />

            {/* Action bar: Play/Resume, Watchlist, Download + overflow menu (audit D9) */}
            <div className="flex flex-wrap items-center gap-2.5 pt-2">
              <button
                type="button"
                disabled={isUnreleasedAnime}
                onClick={() => onPlay(target, false)}
                className="btn-press h-10 px-5 rounded-lg bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] font-semibold text-[14px] inline-flex items-center gap-2 cursor-pointer disabled:opacity-45 disabled:cursor-not-allowed"
              >
                <Play className="h-3.5 w-3.5 fill-current translate-x-[1px]" />
                <span>{primaryCtaLabel}</span>
                {primaryOffline && (
                  <span className="ml-0.5 px-1.5 py-0.5 rounded bg-black/10 text-[11px]">
                    Offline
                  </span>
                )}
              </button>

              <button
                type="button"
                onClick={handleToggleWatchlist}
                className={`btn-press h-10 px-4 rounded-lg border text-[13px] font-medium inline-flex items-center gap-2 cursor-pointer ${
                  inWatchlist
                    ? "bg-white/[0.12] border-white/[0.2] text-[var(--ink-primary)]"
                    : "bg-[var(--surface-1)]/90 hover:bg-[#1a1a22] border-white/[0.1] text-[#d4d4dc]"
                }`}
              >
                {inWatchlist ? (
                  <Check className="h-3.5 w-3.5" />
                ) : (
                  <Bookmark className="h-3.5 w-3.5" />
                )}
                <span>{inWatchlist ? "In Watchlist" : "Watchlist"}</span>
              </button>

              {canDownload &&
                (!isAnime || detail.type === "movie") &&
                (() => {
                  if (detail.type === "movie") {
                    const activeDl = activeDownloadByContent.get(detail.id);
                    if (activeDl) {
                      const isPaused = activeDl.status === "paused";
                      const pct = Math.round(activeDl.progress);
                      return (
                        <div className="relative h-10 rounded-lg bg-[var(--surface-1)]/95 border border-white/[0.12] overflow-hidden inline-flex items-center">
                          <div
                            className="absolute inset-0 bg-[var(--accent)]/20 pointer-events-none origin-left transition-transform duration-200 ease-out"
                            style={{ transform: `scaleX(${Math.max(0.04, pct / 100)})` }}
                          />
                          <div className="relative flex items-center gap-2 pl-3.5 pr-1.5">
                            <span className="tabular-nums text-[13px] font-medium text-[var(--ink-primary)]">
                              {isPaused
                                ? `Paused · ${pct}%`
                                : activeDl.status === "queued"
                                  ? "Queued…"
                                  : pct >= 96
                                    ? "Finishing…"
                                    : `Downloading ${pct}%`}
                            </span>
                            <button
                              type="button"
                              title={isPaused ? "Resume download" : "Pause download"}
                              aria-label={isPaused ? "Resume download" : "Pause download"}
                              onClick={() =>
                                isPaused
                                  ? onResumeDownload(activeDl.id)
                                  : onPauseDownload(activeDl.id)
                              }
                              className="btn-press h-7 w-7 rounded-md bg-white/[0.08] hover:bg-white/[0.16] text-[var(--ink-primary)] flex items-center justify-center cursor-pointer"
                            >
                              {isPaused ? (
                                <Play className="h-3 w-3 fill-current translate-x-[0.5px]" />
                              ) : (
                                <Pause className="h-3 w-3 fill-current" />
                              )}
                            </button>
                            <button
                              type="button"
                              title="Cancel download"
                              aria-label="Cancel download"
                              onClick={() => requestCancelDownload(activeDl)}
                              className="btn-press h-7 w-7 rounded-md bg-white/[0.06] hover:bg-rose-500/25 text-[var(--ink-secondary)] hover:text-rose-200 flex items-center justify-center cursor-pointer"
                            >
                              <X className="h-3.5 w-3.5" />
                            </button>
                          </div>
                        </div>
                      );
                    }
                    if (primaryOffline) return null;
                    return (
                      <button
                        type="button"
                        onClick={() =>
                          openSingleDownloadPicker(
                            {
                              ott: detail.ott,
                              titleId: detail.id,
                              contentId: target.contentId,
                              title: detail.title,
                              epLabel: "",
                              poster: detail.poster,
                              durationHintSec: parseRuntimeSeconds(detail.runtime),
                              provider: animeSource,
                            },
                            detail.runtime || "Movie",
                          )
                        }
                        className="btn-press h-10 px-4 rounded-lg bg-[var(--surface-1)]/90 hover:bg-[#1a1a22] border border-white/[0.1] text-[13px] font-medium text-[#d4d4dc] inline-flex items-center gap-2 cursor-pointer"
                      >
                        <Download className="h-3.5 w-3.5" />
                        <span>Download</span>
                      </button>
                    );
                  }

                  const hasActiveShow = showActiveDownloads.length > 0;
                  const runningShow = showActiveDownloads.filter(
                    (d) => d.status === "downloading" || d.status === "queued",
                  );
                  const allPaused = hasActiveShow && runningShow.length === 0;
                  const avgPct = hasActiveShow
                    ? Math.round(
                        showActiveDownloads.reduce((s, d) => s + d.progress, 0) /
                          showActiveDownloads.length,
                      )
                    : 0;

                  return hasActiveShow ? (
                    <div className="relative h-10 rounded-lg bg-[var(--surface-1)]/95 border border-white/[0.12] overflow-hidden inline-flex items-center">
                      <div
                        className="absolute inset-0 bg-[var(--accent)]/20 pointer-events-none origin-left transition-transform duration-200 ease-out"
                        style={{ transform: `scaleX(${Math.max(0.04, avgPct / 100)})` }}
                      />
                      <div className="relative flex items-center gap-2 pl-3.5 pr-1.5">
                        <span className="tabular-nums text-[13px] font-medium text-[var(--ink-primary)]">
                          {allPaused
                            ? `Paused · ${showActiveDownloads.length} ep${showActiveDownloads.length > 1 ? "s" : ""}`
                            : `Downloading ${showActiveDownloads.length} ep${showActiveDownloads.length > 1 ? "s" : ""} · ${avgPct}%`}
                        </span>
                        <button
                          type="button"
                          title={allPaused ? "Resume all" : "Pause all"}
                          aria-label={allPaused ? "Resume all downloads" : "Pause all downloads"}
                          onClick={() => {
                            if (allPaused) {
                              showActiveDownloads.forEach((d) => onResumeDownload(d.id));
                            } else {
                              runningShow.forEach((d) => onPauseDownload(d.id));
                            }
                          }}
                          className="btn-press h-7 w-7 rounded-md bg-white/[0.08] hover:bg-white/[0.16] text-[var(--ink-primary)] flex items-center justify-center cursor-pointer"
                        >
                          {allPaused ? (
                            <Play className="h-3 w-3 fill-current translate-x-[0.5px]" />
                          ) : (
                            <Pause className="h-3 w-3 fill-current" />
                          )}
                        </button>
                        <button
                          type="button"
                          title="Cancel all downloads for this show"
                          aria-label="Cancel all downloads for this show"
                          onClick={() => requestCancelShowDownloads(showActiveDownloads)}
                          className="btn-press h-7 w-7 rounded-md bg-white/[0.06] hover:bg-rose-500/25 text-[var(--ink-secondary)] hover:text-rose-200 flex items-center justify-center cursor-pointer"
                        >
                          <X className="h-3.5 w-3.5" />
                        </button>
                      </div>
                    </div>
                  ) : (
                    <button
                      type="button"
                      disabled={queueingBulk !== null}
                      onClick={handleDownloadEntireShow}
                      className="btn-press h-10 px-4 rounded-lg bg-[var(--surface-1)]/90 hover:bg-[#1a1a22] border border-white/[0.1] text-[13px] font-medium text-[#d4d4dc] inline-flex items-center gap-2 cursor-pointer disabled:opacity-50"
                    >
                      {queueingBulk === "show" ? (
                        <Loader2 className="h-3.5 w-3.5 animate-spin" />
                      ) : (
                        <Download className="h-3.5 w-3.5" />
                      )}
                      <span>
                        {queueingBulk === "show" ? "Preparing…" : "Download all episodes"}
                      </span>
                    </button>
                  );
                })()}

              {/* Overflow menu for TV, mpv, and Trailer (audit D9) */}
              {(!embeddedOnly || meta?.trailerKey) && <div className="relative">
                <button
                  ref={heroMenuTriggerRef}
                  type="button"
                  aria-haspopup="menu"
                  aria-expanded={heroMenuOpen}
                  aria-label="More actions"
                  onClick={() => setHeroMenuOpen((v) => !v)}
                  className={`btn-press h-10 w-10 rounded-lg border inline-flex items-center justify-center cursor-pointer ${
                    isPlayingThisOnTv
                      ? "bg-[var(--accent)]/18 border-[var(--accent)]/45 text-[var(--accent)]"
                      : "bg-[var(--surface-1)]/90 hover:bg-[#1a1a22] border-white/[0.1] text-[#d4d4dc]"
                  }`}
                >
                  {isCastingThis ? (
                    <Loader2 className="h-4 w-4 animate-spin text-[var(--accent)]" />
                  ) : (
                    <MoreHorizontal className="h-4 w-4" />
                  )}
                </button>
                <OverflowMenu
                  open={heroMenuOpen}
                  onClose={() => setHeroMenuOpen(false)}
                  triggerRef={heroMenuTriggerRef}
                  ariaLabel="More title actions"
                  align="left"
                >
                  {!embeddedOnly && <button
                    type="button"
                    role="menuitem"
                    disabled={isCastingThis}
                    onClick={() => {
                      setHeroMenuOpen(false);
                      if (isPlayingThisOnTv) onOpenTvRemote();
                      else onCastToTv(target);
                    }}
                    className="w-full px-3 py-2 rounded-lg text-[13px] text-[var(--ink-primary)] hover:bg-white/[0.08] flex items-center gap-2.5 text-left cursor-pointer disabled:opacity-60"
                  >
                    <Tv
                      className={`h-3.5 w-3.5 shrink-0 ${
                        isPlayingThisOnTv || (activeTv && tvReachable)
                          ? "text-[var(--accent)]"
                          : "text-[var(--ink-secondary)]"
                      }`}
                    />
                    <span className="truncate">
                      {isCastingThis
                        ? "Sending to TV…"
                        : isPlayingThisOnTv && activeTv
                          ? `On ${activeTv.name} · Remote`
                          : activeTv
                            ? `Play on ${activeTv.name}`
                            : "Play on TV"}
                    </span>
                  </button>}
                  {mpvAvailable && !embeddedOnly && (
                    <button
                      type="button"
                      role="menuitem"
                      onClick={() => {
                        setHeroMenuOpen(false);
                        onPlay(target, true);
                      }}
                      className="w-full px-3 py-2 rounded-lg text-[13px] text-[var(--ink-primary)] hover:bg-white/[0.08] flex items-center gap-2.5 text-left cursor-pointer"
                    >
                      <ExternalLink className="h-3.5 w-3.5 shrink-0 text-[var(--ink-secondary)]" />
                      <span>Open in mpv</span>
                    </button>
                  )}
                  {meta?.trailerKey && (
                    <a
                      role="menuitem"
                      href={`https://www.youtube.com/watch?v=${meta.trailerKey}`}
                      target="_blank"
                      rel="noreferrer"
                      onClick={(e) => {
                        e.preventDefault();
                        setHeroMenuOpen(false);
                        const url = `https://www.youtube.com/watch?v=${meta.trailerKey}`;
                        api
                          .openExternalUrl(url)
                          .catch((err) =>
                            onToast(mapFriendlyError(err, "Couldn't open the trailer link.")),
                          );
                      }}
                      className="w-full px-3 py-2 rounded-lg text-[13px] text-[var(--ink-primary)] hover:bg-white/[0.08] flex items-center gap-2.5 text-left"
                    >
                      <Play className="h-3.5 w-3.5 shrink-0 text-[var(--ink-secondary)]" />
                      <span>Watch trailer</span>
                    </a>
                  )}
                </OverflowMenu>
              </div>}
            </div>
          </div>

          {(displayMoreDetails.length > 0 || detail.langs.length > 0) && (
            <DetailFacts
              className="rounded-xl bg-[var(--surface-1)]/92 border border-white/[0.08] p-4 !space-y-2.5"
              facts={[
                ...(detail.langs.length > 0
                  ? [{ key: "Audio", value: detail.langs.map((l) => l.label).join(", ") }]
                  : []),
                ...displayMoreDetails.slice(0, 4),
              ]}
            />
          )}
        </div>
      </div>

      {/* Body sections — series: Episodes → More like this → Cast (audit A3) */}
      <div className="px-6 sm:px-8 pt-4 space-y-10">
        {sectionOrder.map((id) => sections[id])}
      </div>

      <DownloadPickerModal
        target={pickerTarget}
        defaultLanguages={settings.downloadAudioLangs}
        onConfirm={handleConfirmDownloadPicker}
        onClose={() => {
          setPickerTarget(null);
          setPickerBatchLabel(null);
        }}
      />

      <ConfirmActionModal
        open={cancelConfirm !== null}
        title={cancelConfirm?.title ?? "Cancel download?"}
        description={cancelConfirm?.description ?? "Cancelling discards progress saved so far."}
        confirmLabel="Cancel download"
        cancelLabel="Keep"
        onConfirm={() => {
          if (cancelConfirm) {
            cancelConfirm.ids.forEach((id) => onCancelDownload(id));
          }
          setCancelConfirm(null);
        }}
        onClose={() => setCancelConfirm(null)}
      />
    </div>
  );
}
