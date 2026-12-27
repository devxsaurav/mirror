import { useLibraryStore } from "@mirror/client";
import { AnimeArtwork } from "./AnimeArtwork";
import { useEffect, useId, useMemo, useRef, useState, type FormEvent } from "react";
import {
  AlertCircle,
  ArrowLeft,
  Bookmark,
  Check,
  CheckCircle2,
  Circle,
  Download,
  HardDrive,
  KeyRound,
  Loader2,
  Pause,
  Play,
  RefreshCw,
  RotateCw,
  Star,
} from "lucide-react";
import {
  canStartDownloads,
  DEFAULT_ANIME_PROVIDER_OPTIONS,
  downloadNeedsOtp,
  filterAnimeProvidersForAudio,
  findSeasonForSelection,
  formatTime,
  getAnimeAudioFromIds,
  getAnimeAudioLabel,
  getReleasedEpisodeCount,
  isAnimeOtt,
  isVegaOtt,
  usesPosterArt,
  isWatchProgressCompleted,
  parseRuntimeSeconds,
  pickInitialSeasonId,
  providersToOptions,
  proxyImg,
  remapAnimeEpisodesAudio,
  resolveAnimePreferences,
  resolveWatchProgressMs,
  switchAnimeSeasonAudio,
  applyDownloadChoice,
  type DownloadChoice,
  validateAnimeEpisodeJump,
  type ActivePlaybackTarget,
  type AnimeAudioEdition,
  type AnimeProviderInfo,
  type AppSettings,
  type DownloadRecord,
  type EnqueueDownloadRequest,
  type Episode,
  type Ott,
  type PlatformCapabilities,
  type SeriesPrimaryCta,
  type TitleBundle,
  type WatchProgress,
} from "@mirror/client";
import {
  CastStrip,
  DetailFacts,
  filterNonImdbDetailFacts,
  GenrePills,
  MediaImage,
  OttBadge,
  PosterCard,
  resolveTitleScoreBadge,
  Select,
  useTitleCast,
  useTitleImdbRating,
} from "@mirror/ui";
import { api } from "../api";
import { getDownloadRowPresentation, selectLatestDownloadsByContentId } from "../downloadState";
import { formatUserError } from "../errors";
import { isPortraitPosterUrl } from "../layout";
import { DownloadSheet } from "./DownloadSheet";
import {
  cancelSeasonRequests,
  canStartNonSupersedingSeasonRequest,
  createSeasonRequestTracker,
  finishSeasonRequest,
  getSeasonRequestFlags,
  isCurrentSeasonRequest,
  mergeSeasonPage,
  remapEpisodesForAudio,
  resolveAnimeSeasonSelection,
  resolveInitialAnimeSeasonId,
  startSeasonRequest,
  type SeasonErrorState,
  type SeasonRequestKind,
  type SeasonRequestTracker,
} from "./titleDetailSeasonState";

interface TitleDetailViewProps {
  ott: Ott;
  titleId: string;
  proxyBaseUrl: string;
  settings: AppSettings;
  capabilities: PlatformCapabilities;
  downloads: DownloadRecord[];
  progressSyncVersion: number;
  onBack: () => void;
  onOpenTitle: (ott: Ott, id: string) => void;
  onPlay: (target: ActivePlaybackTarget) => void;
  onEnqueueDownloads: (reqs: EnqueueDownloadRequest[]) => Promise<void>;
  onPauseDownload: (id: string) => Promise<void>;
  onResumeDownload: (id: string) => Promise<void>;
  onOpenOtp?: () => void;
  onWatchlistChanged: (added: boolean) => void;
  onProgressChanged: () => void;
  onToast: (msg: string) => void;
}

const FOCUS_RING =
  "focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60";

export function TitleDetailView({
  ott,
  titleId,
  proxyBaseUrl,
  settings,
  capabilities,
  downloads,
  progressSyncVersion,
  onBack,
  onOpenTitle,
  onPlay,
  onEnqueueDownloads,
  onPauseDownload,
  onResumeDownload,
  onOpenOtp,
  onWatchlistChanged,
  onProgressChanged,
  onToast,
}: TitleDetailViewProps) {
  const [bundle, setBundle] = useState<TitleBundle | null>(null);
  const [progressMap, setProgressMap] = useState<Record<string, WatchProgress>>({});
  const [episodes, setEpisodes] = useState<Episode[]>([]);
  const [selectedSeasonId, setSelectedSeasonId] = useState("");
  const [nextPage, setNextPage] = useState<number | null>(null);
  const [loading, setLoading] = useState(true);
  const [activeSeasonRequest, setActiveSeasonRequest] = useState<SeasonRequestKind | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [seasonError, setSeasonError] = useState<SeasonErrorState | null>(null);
  const [retryNonce, setRetryNonce] = useState(0);
  const [inWatchlist, setInWatchlist] = useState(false);
  const watchlist = useLibraryStore((state) => state.watchlist);
  useEffect(() => {
    setInWatchlist(watchlist.some((item) => item.ott === ott && item.titleId === titleId));
  }, [watchlist, ott, titleId]);
  const [togglingWatchlist, setTogglingWatchlist] = useState(false);
  const [togglingWatchedIds, setTogglingWatchedIds] = useState<Set<string>>(() => new Set());
  const [seriesCta, setSeriesCta] = useState<SeriesPrimaryCta | null>(null);
  const [backdropFailed, setBackdropFailed] = useState(false);
  const [animeProviders, setAnimeProviders] = useState<AnimeProviderInfo[]>([]);
  const [selectedProvider, setSelectedProvider] = useState<string>(
    () => resolveAnimePreferences(settings).provider,
  );
  const [loadedMinPage, setLoadedMinPage] = useState(1);
  const [episodeJumpInput, setEpisodeJumpInput] = useState("");
  const [episodeJumpError, setEpisodeJumpError] = useState<string | null>(null);
  const [episodeJumpStatus, setEpisodeJumpStatus] = useState("");
  const [highlightedEpisodeNum, setHighlightedEpisodeNum] = useState<number | null>(null);
  const [jumpScrollSeq, setJumpScrollSeq] = useState(0);
  const [showErrorDetails, setShowErrorDetails] = useState(false);
  const [downloadDraft, setDownloadDraft] = useState<
    { contentId: string; epLabel: string; runtimeStr: string }[] | null
  >(null);
  const seasonTrackerRef = useRef<SeasonRequestTracker>(createSeasonRequestTracker());
  const { loadingSeason, jumpingEpisode } = getSeasonRequestFlags(activeSeasonRequest);
  const jumpInputId = useId();
  const jumpErrorId = useId();
  const jumpInputRef = useRef<HTMLInputElement | null>(null);
  const episodeRowRefs = useRef<Map<number, HTMLDivElement>>(new Map());
  const episodeActionRefs = useRef<Map<number, HTMLButtonElement>>(new Map());

  const isAnime = isAnimeOtt(ott);
  // VegaPlay only plays in its own page, so there is nothing to download.
  const downloadsEnabled = !isVegaOtt(ott) && canStartDownloads(capabilities, false);
  const preferredAnimeAudio = resolveAnimePreferences(settings).audioEdition;
  const preferredAnimeAudioRef = useRef<AnimeAudioEdition>(preferredAnimeAudio);
  preferredAnimeAudioRef.current = preferredAnimeAudio;
  const prevPreferredAudioRef = useRef<AnimeAudioEdition>(preferredAnimeAudio);
  const activeAudioRef = useRef<AnimeAudioEdition>(preferredAnimeAudio);
  const fetchedTitleImdb = useTitleImdbRating(bundle?.detail ?? null, api.getTitleImdbRating);
  const cast = useTitleCast(bundle?.detail ?? null, api.getTitleCast);

  const beginSeasonRequest = (kind: SeasonRequestKind): number => {
    const reqId = startSeasonRequest(seasonTrackerRef.current, kind);
    setActiveSeasonRequest(kind);
    return reqId;
  };

  const endSeasonRequest = (reqId: number) => {
    if (isCurrentSeasonRequest(seasonTrackerRef.current, reqId)) {
      setActiveSeasonRequest(finishSeasonRequest(seasonTrackerRef.current, reqId));
    }
  };

  useEffect(() => {
    setSelectedProvider(resolveAnimePreferences(settings).provider);
  }, [settings]);

  useEffect(() => {
    if (prevPreferredAudioRef.current === preferredAnimeAudio) return;
    prevPreferredAudioRef.current = preferredAnimeAudio;
    if (!isAnime) return;
    activeAudioRef.current = preferredAnimeAudio;
    setSelectedSeasonId((curr) =>
      curr ? switchAnimeSeasonAudio(curr, preferredAnimeAudio) ?? curr : curr,
    );
    setEpisodes((prev) => remapAnimeEpisodesAudio(prev, preferredAnimeAudio));
  }, [isAnime, preferredAnimeAudio]);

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
    if (!isAnime) {
      setAnimeProviders([]);
      return;
    }
    let cancelled = false;
    api
      .listAnimeProviders()
      .then((list) => {
        if (!cancelled && Array.isArray(list)) {
          setAnimeProviders(list);
        }
      })
      .catch(() => {});
    return () => {
      cancelled = true;
    };
  }, [isAnime]);

  const downloadByContentId = useMemo(
    () => selectLatestDownloadsByContentId(downloads, ott, titleId),
    [downloads, ott, titleId],
  );

  useEffect(() => {
    let cancelled = false;
    const audioAtStart = preferredAnimeAudioRef.current;
    activeAudioRef.current = audioAtStart;
    setActiveSeasonRequest(cancelSeasonRequests(seasonTrackerRef.current));
    setLoading(true);
    setError(null);
    setSeasonError(null);
    setBundle(null);
    setSeriesCta(null);
    setEpisodes([]);
    setSelectedSeasonId("");
    setNextPage(null);
    setProgressMap({});
    setInWatchlist(false);
    setTogglingWatchlist(false);
    setTogglingWatchedIds(new Set());
    setBackdropFailed(false);
    setLoadedMinPage(1);
    setEpisodeJumpInput("");
    setEpisodeJumpError(null);
    setEpisodeJumpStatus("");
    setHighlightedEpisodeNum(null);
    setJumpScrollSeq(0);

    api
      .getTitle(ott, titleId)
      .then(async (res) => {
        if (cancelled) return;
        setBundle(res);
        setProgressMap(res.progress);
        setInWatchlist(res.inWatchlist);

        if (res.detail.type === "series") {
          const pickedSeasonId = pickInitialSeasonId(
            res.detail.seasons,
            res.progress,
            res.detail.seasonId,
          );
          const initSeasonId = isAnime
            ? resolveInitialAnimeSeasonId({
                seasons: res.detail.seasons,
                detailSeasonId: res.detail.seasonId,
                pickedSeasonId,
                hasProgress: Object.keys(res.progress).length > 0,
                audioAtStart,
                latestAudio: preferredAnimeAudioRef.current,
              })
            : pickedSeasonId;
          if (isAnime) {
            activeAudioRef.current =
              getAnimeAudioFromIds(undefined, initSeasonId) ?? preferredAnimeAudioRef.current;
          }
          setSelectedSeasonId(initSeasonId);
          if (initSeasonId === res.detail.seasonId && res.detail.episodes) {
            const audioForItems = activeAudioRef.current;
            setEpisodes(remapEpisodesForAudio(isAnime, res.detail.episodes.items, audioForItems));
            setNextPage(res.detail.episodes.nextPage);
          } else if (initSeasonId) {
            const initReqId = beginSeasonRequest("season");
            try {
              const page = await api.getSeason(ott, initSeasonId, 1);
              if (!cancelled && isCurrentSeasonRequest(seasonTrackerRef.current, initReqId)) {
                const audioForItems = activeAudioRef.current;
                setEpisodes(remapEpisodesForAudio(isAnime, page.items, audioForItems));
                setNextPage(page.nextPage);
              }
            } catch (seasonErr) {
              if (!cancelled && isCurrentSeasonRequest(seasonTrackerRef.current, initReqId)) {
                setSeasonError({
                  message: formatUserError(seasonErr, `Failed to load episodes. Try again.`).summary,
                  action: "season",
                });
              }
            } finally {
              if (!cancelled) {
                endSeasonRequest(initReqId);
              }
            }
          }
        } else {
          setEpisodes([]);
          setSelectedSeasonId("");
          setNextPage(null);
        }
      })
      .catch((e) => {
        if (!cancelled) setError(String(e));
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });

    return () => {
      cancelled = true;
      cancelSeasonRequests(seasonTrackerRef.current);
    };
  }, [ott, titleId, retryNonce]);

  // Refresh progress & Up Next CTA whenever native playback updates progress
  useEffect(() => {
    if (progressSyncVersion === 0) return;
    let cancelled = false;
    api
      .getTitle(ott, titleId)
      .then((res) => {
        if (!cancelled) {
          setProgressMap(res.progress);
          setInWatchlist(res.inWatchlist);
        }
      })
      .catch(() => {});
    return () => {
      cancelled = true;
    };
  }, [ott, titleId, progressSyncVersion]);

  const selectedSeason = useMemo(
    () => (bundle ? findSeasonForSelection(bundle.detail.seasons, selectedSeasonId) : null),
    [bundle, selectedSeasonId],
  );

  const activeAnimeAudio: AnimeAudioEdition = useMemo(
    () =>
      getAnimeAudioFromIds(undefined, selectedSeasonId) ??
      resolveAnimePreferences(settings).audioEdition,
    [selectedSeasonId, settings],
  );

  const animeProviderOptions = useMemo(() => {
    if (!isAnime) return [];
    const base =
      animeProviders.length === 0
        ? DEFAULT_ANIME_PROVIDER_OPTIONS.filter(
            (o) => activeAnimeAudio !== "dub" || o.note?.toLowerCase() !== "sub only",
          )
        : providersToOptions(filterAnimeProvidersForAudio(animeProviders, activeAnimeAudio));
    return base.map((o) => ({
      value: o.id,
      label: o.label,
      hint: o.note,
    }));
  }, [isAnime, animeProviders, activeAnimeAudio]);

  const effectiveSelectedProvider = useMemo(() => {
    if (!isAnime || selectedProvider === "auto") return "auto";
    return animeProviderOptions.some((o) => o.value === selectedProvider)
      ? selectedProvider
      : "auto";
  }, [isAnime, selectedProvider, animeProviderOptions]);

  useEffect(() => {
    if (!bundle || bundle.detail.type !== "series") {
      setSeriesCta(null);
      return;
    }
    let cancelled = false;
    const effectiveSelectedSeason = selectedSeason
      ? { ...selectedSeason, id: selectedSeasonId || selectedSeason.id }
      : null;
    api
      .resolveSeriesPrimaryCta({
        ott,
        titleId: bundle.detail.id,
        selectedSeason: effectiveSelectedSeason,
        episodes,
        defaultStillUrl: bundle.detail.backdrop || bundle.detail.poster,
      })
      .then((cta) => {
        if (!cancelled) setSeriesCta(cta);
      })
      .catch(() => {});
    return () => {
      cancelled = true;
    };
  }, [bundle, ott, selectedSeason, selectedSeasonId, episodes, progressMap]);

  const handleSwitchTitleAudio = async (nextAudio: AnimeAudioEdition) => {
    if (!isAnime || !selectedSeasonId || nextAudio === activeAudioRef.current) return;
    const nextSeasonId = switchAnimeSeasonAudio(selectedSeasonId, nextAudio) ?? selectedSeasonId;
    activeAudioRef.current = nextAudio;
    setSelectedSeasonId(nextSeasonId);
    setEpisodes((prev) => remapAnimeEpisodesAudio(prev, nextAudio));
    setSeasonError(null);
    setEpisodeJumpError(null);
    setEpisodeJumpStatus("");
    const reqId = beginSeasonRequest("season");
    try {
      const page = await api.getSeason(ott, nextSeasonId, loadedMinPage);
      if (isCurrentSeasonRequest(seasonTrackerRef.current, reqId)) {
        setEpisodes(remapEpisodesForAudio(true, page.items, activeAudioRef.current));
        setNextPage(page.nextPage);
      }
    } catch (e) {
      if (isCurrentSeasonRequest(seasonTrackerRef.current, reqId)) {
        const message = formatUserError(e, `Couldn't load ${getAnimeAudioLabel(nextAudio)} episodes.`).summary;
        setSeasonError({ message, action: "season" });
        onToast(message);
      }
    } finally {
      endSeasonRequest(reqId);
    }
  };

  const handleSelectSeason = async (seasonId: string) => {
    const { resolvedSeasonId, nextAudio } = resolveAnimeSeasonSelection(
      seasonId,
      isAnime,
      activeAudioRef.current,
    );
    if (isAnime) {
      activeAudioRef.current = nextAudio;
    }
    setSelectedSeasonId(resolvedSeasonId);
    setEpisodes([]);
    setNextPage(null);
    setSeasonError(null);
    setLoadedMinPage(1);
    setEpisodeJumpInput("");
    setEpisodeJumpError(null);
    setEpisodeJumpStatus("");
    setHighlightedEpisodeNum(null);
    const reqId = beginSeasonRequest("season");
    try {
      const page = await api.getSeason(ott, resolvedSeasonId, 1);
      if (isCurrentSeasonRequest(seasonTrackerRef.current, reqId)) {
        const audioForItems = activeAudioRef.current;
        setEpisodes(remapEpisodesForAudio(isAnime, page.items, audioForItems));
        setNextPage(page.nextPage);
      }
    } catch (e) {
      if (isCurrentSeasonRequest(seasonTrackerRef.current, reqId)) {
        const message = formatUserError(e, `Failed to load season. Try again.`).summary;
        setSeasonError({ message, action: "season" });
        onToast(message);
      }
    } finally {
      endSeasonRequest(reqId);
    }
  };

  const handleLoadEarlierEpisodes = async () => {
    if (
      loadedMinPage <= 1 ||
      !selectedSeasonId ||
      !canStartNonSupersedingSeasonRequest(seasonTrackerRef.current)
    ) {
      return;
    }
    const prevPage = loadedMinPage - 1;
    const reqId = beginSeasonRequest("earlier");
    setSeasonError(null);
    try {
      const page = await api.getSeason(ott, selectedSeasonId, prevPage);
      if (isCurrentSeasonRequest(seasonTrackerRef.current, reqId)) {
        const audioForItems = activeAudioRef.current;
        setEpisodes((prev) =>
          mergeSeasonPage(prev, page.items, "earlier", isAnime, audioForItems),
        );
        setLoadedMinPage(prevPage);
      }
    } catch (e) {
      if (isCurrentSeasonRequest(seasonTrackerRef.current, reqId)) {
        const message = formatUserError(e, `Failed to load earlier episodes. Try again.`).summary;
        setSeasonError({ message, action: "earlier" });
        onToast(message);
      }
    } finally {
      endSeasonRequest(reqId);
    }
  };

  const handleLoadMoreEpisodes = async () => {
    if (
      !nextPage ||
      !selectedSeasonId ||
      !canStartNonSupersedingSeasonRequest(seasonTrackerRef.current)
    ) {
      return;
    }
    const reqId = beginSeasonRequest("more");
    setSeasonError(null);
    try {
      const page = await api.getSeason(ott, selectedSeasonId, nextPage);
      if (isCurrentSeasonRequest(seasonTrackerRef.current, reqId)) {
        const audioForItems = activeAudioRef.current;
        setEpisodes((prev) =>
          mergeSeasonPage(prev, page.items, "more", isAnime, audioForItems),
        );
        setNextPage(page.nextPage);
      }
    } catch (e) {
      if (isCurrentSeasonRequest(seasonTrackerRef.current, reqId)) {
        const message = formatUserError(e, `Failed to load more episodes. Try again.`).summary;
        setSeasonError({ message, action: "more" });
        onToast(message);
      }
    } finally {
      endSeasonRequest(reqId);
    }
  };

  const handleRetrySeasonError = () => {
    if (!seasonError || !canStartNonSupersedingSeasonRequest(seasonTrackerRef.current)) return;
    if (seasonError.action === "earlier") {
      void handleLoadEarlierEpisodes();
    } else if (seasonError.action === "more") {
      void handleLoadMoreEpisodes();
    } else if (selectedSeasonId) {
      void handleSelectSeason(selectedSeasonId);
    }
  };

  if (loading) {
    return (
      <div className="h-full flex flex-col overflow-hidden bg-[#08080a]">
        <header className="ios-header-bar shrink-0 border-b border-white/[0.065] pl-[calc(12px+env(safe-area-inset-left,0px))] pr-[calc(12px+env(safe-area-inset-right,0px))] pb-2 flex items-center justify-between gap-2 z-20">
          <button
            type="button"
            onClick={onBack}
            aria-label="Go back"
            className={`btn-press min-h-[44px] min-w-[44px] rounded-xl text-[#f4f4f6] flex items-center justify-center cursor-pointer ${FOCUS_RING}`}
          >
            <ArrowLeft className="h-5 w-5" aria-hidden="true" />
          </button>
          <div className="h-4 w-32 rounded skeleton-shimmer" aria-hidden="true" />
          <span className="w-[44px] shrink-0" aria-hidden="true" />
        </header>
        <div className="flex-1 overflow-hidden" aria-busy="true">
          <span className="sr-only" role="status" aria-live="polite">
            Loading title details…
          </span>
          <div className="h-[min(260px,42dvh)] w-full skeleton-shimmer" />
          <div className="pl-[calc(16px+env(safe-area-inset-left,0px))] sm:pl-[calc(24px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] sm:pr-[calc(24px+env(safe-area-inset-right,0px))] -mt-8 relative space-y-5">
            <div className="space-y-2.5">
              <div className="flex items-center gap-2">
                <div className="h-5 w-16 rounded skeleton-shimmer" />
                <div className="h-5 w-12 rounded skeleton-shimmer" />
                <div className="h-5 w-14 rounded skeleton-shimmer" />
              </div>
              <div className="h-7 w-2/3 rounded skeleton-shimmer" />
            </div>
            <div className="flex items-center gap-2.5">
              <div className="flex-1 h-12 rounded-xl skeleton-shimmer" />
              <div className="h-12 w-12 rounded-xl skeleton-shimmer shrink-0" />
            </div>
            <div className="space-y-2">
              <div className="h-4 w-full rounded skeleton-shimmer" />
              <div className="h-4 w-11/12 rounded skeleton-shimmer" />
              <div className="h-4 w-3/4 rounded skeleton-shimmer" />
            </div>
          </div>
        </div>
      </div>
    );
  }

  if (error || !bundle) {
    const friendly = formatUserError(error, "This title is currently unavailable.");
    return (
      <div className="h-full flex flex-col overflow-hidden bg-[#08080a]">
        <header className="ios-header-bar shrink-0 border-b border-white/[0.065] pl-[calc(12px+env(safe-area-inset-left,0px))] pr-[calc(12px+env(safe-area-inset-right,0px))] pb-2 flex items-center justify-between gap-2 z-20">
          <button
            type="button"
            onClick={onBack}
            aria-label="Go back"
            className={`btn-press min-h-[44px] min-w-[44px] rounded-xl text-[#f4f4f6] flex items-center justify-center cursor-pointer ${FOCUS_RING}`}
          >
            <ArrowLeft className="h-5 w-5" aria-hidden="true" />
          </button>
          <span className="font-display text-[15px] font-semibold text-[#f4f4f6]">Details</span>
          <span className="w-[44px] shrink-0" aria-hidden="true" />
        </header>
        <div
          role="alert"
          className="flex-1 flex flex-col items-center justify-center gap-4 pl-[calc(24px+env(safe-area-inset-left,0px))] pr-[calc(24px+env(safe-area-inset-right,0px))] py-6 text-center"
        >
          <div className="h-11 w-11 rounded-2xl bg-rose-500/10 border border-rose-400/25 flex items-center justify-center text-rose-300">
            <AlertCircle className="h-5 w-5" aria-hidden="true" />
          </div>
          <div className="space-y-1.5 max-w-[38ch]">
            <h1 className="font-display text-[18px] font-semibold text-[#f4f4f6]">
              Couldn’t load title
            </h1>
            <p className="text-[13.5px] text-[#9b9ba8] leading-relaxed">
              {friendly.summary}
            </p>
            {friendly.detail && (
              <div className="pt-0.5">
                <button
                  type="button"
                  onClick={() => setShowErrorDetails((v) => !v)}
                  className="text-[12px] text-[#9b9ba8] underline underline-offset-2 cursor-pointer"
                >
                  {showErrorDetails ? "Hide details" : "Show details"}
                </button>
                {showErrorDetails && (
                  <p className="mt-1.5 rounded-lg bg-[#111115] border border-white/[0.08] p-2.5 text-[11.5px] text-[#9b9ba8] break-words text-left">
                    {friendly.detail}
                  </p>
                )}
              </div>
            )}
          </div>
          <div className="flex flex-wrap items-center justify-center gap-2.5">
            <button
              type="button"
              onClick={() => setRetryNonce((n) => n + 1)}
              className={`btn-press min-h-[44px] px-5 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13.5px] font-semibold inline-flex items-center gap-1.5 cursor-pointer ${FOCUS_RING}`}
            >
              <RefreshCw className="h-4 w-4" aria-hidden="true" />
              <span>Retry</span>
            </button>
            <button
              type="button"
              onClick={onBack}
              className={`btn-press min-h-[44px] px-5 rounded-xl bg-[#111115] border border-white/[0.1] text-[#f4f4f6] text-[13.5px] font-medium cursor-pointer ${FOCUS_RING}`}
            >
              Go back
            </button>
          </div>
        </div>
      </div>
    );
  }

  const { detail } = bundle;
  const displayMoreDetails = filterNonImdbDetailFacts(detail.moreDetails);
  const scoreBadge = resolveTitleScoreBadge({
    type: detail.type,
    ott: detail.ott,
    providerImdbRating: detail.imdbRating,
    providerMoreDetails: detail.moreDetails,
    fetchedTitleImdbRating: fetchedTitleImdb,
  });
  const movieProgress = detail.type === "movie" ? progressMap[detail.id] : undefined;
  const movieStartSec =
    movieProgress && !isWatchProgressCompleted(movieProgress)
      ? resolveWatchProgressMs(movieProgress).positionMs / 1000
      : 0;
  const seasonLabels = detail.seasons.map(({ label }) =>
    isAnime ? label.match(/\bSeason +[0-9]+(?: +(?:Cour|Part) +[0-9]+)?$/i)?.[0] ?? label : label,
  );
  const distinctSeasonLabels = new Set(seasonLabels).size === seasonLabels.length;
  const movieDownload = downloadByContentId.get(detail.id);
  const movieOfflineId =
    movieDownload?.status === "completed" && movieDownload.fileExists
      ? movieDownload.id
      : undefined;

  const releasedEpisodes = getReleasedEpisodeCount(selectedSeason, episodes);
  const isUnreleasedAnime =
    isAnime &&
    !loadingSeason &&
    episodes.length === 0 &&
    (selectedSeason ? selectedSeason.episodes === 0 : detail.seasons.every((s) => s.episodes === 0));

  const handleEpisodeJumpSubmit = async (e: FormEvent) => {
    e.preventDefault();
    if (
      !isAnime ||
      !selectedSeasonId ||
      !canStartNonSupersedingSeasonRequest(seasonTrackerRef.current)
    ) {
      return;
    }
    const validation = validateAnimeEpisodeJump(episodeJumpInput, releasedEpisodes);
    if (!validation.ok) {
      setEpisodeJumpError(validation.message);
      setEpisodeJumpStatus("");
      jumpInputRef.current?.focus();
      return;
    }

    setEpisodeJumpError(null);
    if (episodes.some((ep) => ep.num === validation.episodeNumber)) {
      setHighlightedEpisodeNum(validation.episodeNumber);
      setJumpScrollSeq((n) => n + 1);
      setEpisodeJumpStatus(`Showing episode ${validation.episodeNumber}`);
      return;
    }

    setSeasonError(null);
    const reqId = beginSeasonRequest("jump");
    try {
      const page = await api.getSeason(ott, selectedSeasonId, validation.page);
      if (!isCurrentSeasonRequest(seasonTrackerRef.current, reqId)) return;
      const audioForItems = activeAudioRef.current;
      const items = remapEpisodesForAudio(isAnime, page.items, audioForItems);
      if (!items.some((ep) => ep.num === validation.episodeNumber)) {
        setEpisodeJumpError(`Episode ${validation.episodeNumber} isn't released yet.`);
        setEpisodeJumpStatus("");
        jumpInputRef.current?.focus();
        return;
      }
      setEpisodes(items);
      setNextPage(page.nextPage);
      setLoadedMinPage(validation.page);
      setHighlightedEpisodeNum(validation.episodeNumber);
      setJumpScrollSeq((n) => n + 1);
      setEpisodeJumpStatus(`Showing episode ${validation.episodeNumber}`);
    } catch (err) {
      if (isCurrentSeasonRequest(seasonTrackerRef.current, reqId)) {
        setEpisodeJumpError(formatUserError(err, `Couldn't load episode ${validation.episodeNumber}. Try again.`).summary);
        setEpisodeJumpStatus("");
      }
    } finally {
      endSeasonRequest(reqId);
    }
  };

  const ctaAnimeAudio = isAnime
    ? getAnimeAudioFromIds(seriesCta?.contentId, seriesCta?.seasonId || selectedSeasonId) ??
      activeAnimeAudio
    : null;
  const ctaAudioSuffix = ctaAnimeAudio ? ` · ${getAnimeAudioLabel(ctaAnimeAudio, true)}` : "";

  const isSeriesLoadingInitial =
    detail.type === "series" && loadingSeason && episodes.length === 0 && !seriesCta;
  const isSeriesNoEpisodes =
    detail.type === "series" &&
    !loadingSeason &&
    episodes.length === 0 &&
    !seriesCta &&
    !isUnreleasedAnime;
  const primaryDisabled = isUnreleasedAnime || isSeriesLoadingInitial || isSeriesNoEpisodes;

  const basePrimaryLabel =
    detail.type === "series"
      ? seriesCta?.label || "Play S1 · E1"
      : movieStartSec > 5
        ? `Resume (${formatTime(movieStartSec)})`
        : "Play";
  const primaryLabel = isUnreleasedAnime
    ? "Not yet aired"
    : isSeriesLoadingInitial
      ? "Loading episodes…"
      : isSeriesNoEpisodes
        ? "No episodes"
        : isAnime
          ? `${basePrimaryLabel}${ctaAudioSuffix}`
          : basePrimaryLabel;
  const pinnedAnimeProvider = isAnime ? effectiveSelectedProvider : undefined;

  const handlePrimaryPlay = () => {
    if (primaryDisabled) return;
    if (detail.type === "movie") {
      onPlay({
        ott,
        titleId: detail.id,
        contentId: detail.id,
        seasonId: "",
        title: detail.title,
        epLabel: "",
        epTitle: "",
        poster: detail.poster,
        backdrop: detail.backdrop || detail.poster,
        startSec: movieStartSec,
        offlineDownloadId: movieOfflineId,
        trackPref: bundle.trackPref,
        skipRange: bundle.skipRange,
        animeProvider: pinnedAnimeProvider,
      });
      return;
    }

    if (seriesCta) {
      const idx = episodes.findIndex((e) => e.id === seriesCta.contentId);
      const nextEp = idx >= 0 && idx + 1 < episodes.length ? episodes[idx + 1] : undefined;
      const dl = downloadByContentId.get(seriesCta.contentId);
      onPlay({
        ott,
        titleId: detail.id,
        contentId: seriesCta.contentId,
        seasonId: seriesCta.seasonId,
        title: detail.title,
        epLabel: `S${seriesCta.seasonNum} E${seriesCta.episodeNum}`,
        epTitle: seriesCta.episodeTitle,
        poster: detail.poster,
        backdrop: seriesCta.stillUrl || detail.backdrop || detail.poster,
        startSec: seriesCta.startPositionMs / 1000,
        offlineDownloadId: dl?.status === "completed" && dl.fileExists ? dl.id : undefined,
        nextEpisode: nextEp
          ? {
              contentId: nextEp.id,
              seasonId: selectedSeasonId,
              epLabel: `S${selectedSeason?.number || seriesCta.seasonNum} E${nextEp.num || idx + 2}`,
              epTitle: nextEp.title,
            }
          : undefined,
        trackPref: bundle.trackPref,
        skipRange: bundle.skipRange,
        animeProvider: pinnedAnimeProvider,
      });
      return;
    }

    const first = episodes[0];
    if (first) handlePlayEpisode(first, 0);
  };

  const handlePlayEpisode = (ep: Episode, idx: number) => {
    const sNum = selectedSeason?.number || 1;
    const epNum = ep.num || idx + 1;
    const prog = progressMap[ep.id];
    const startSec =
      prog && !isWatchProgressCompleted(prog) ? resolveWatchProgressMs(prog).positionMs / 1000 : 0;
    const nextEp = episodes[idx + 1];
    const dl = downloadByContentId.get(ep.id);

    onPlay({
      ott,
      titleId: detail.id,
      contentId: ep.id,
      seasonId: selectedSeasonId,
      title: detail.title,
      epLabel: `S${sNum} E${epNum}`,
      epTitle: ep.title,
      poster: detail.poster,
      backdrop: ep.still || detail.backdrop || detail.poster,
      startSec,
      offlineDownloadId: dl?.status === "completed" && dl.fileExists ? dl.id : undefined,
      nextEpisode: nextEp
        ? {
            contentId: nextEp.id,
            seasonId: selectedSeasonId,
            epLabel: `S${sNum} E${nextEp.num || idx + 2}`,
            epTitle: nextEp.title,
          }
        : undefined,
      trackPref: bundle.trackPref,
      skipRange: bundle.skipRange,
      animeProvider: pinnedAnimeProvider,
    });
  };

  const handleToggleWatched = async (ep: Episode, idx: number) => {
    if (togglingWatchedIds.has(ep.id)) return;
    setTogglingWatchedIds((prev) => {
      const next = new Set(prev);
      next.add(ep.id);
      return next;
    });
    const sNum = selectedSeason?.number || 1;
    const epNum = ep.num || idx + 1;
    const existing = progressMap[ep.id];
    const nextCompleted = !(existing && isWatchProgressCompleted(existing));
    const durSec = existing?.durationSec || parseRuntimeSeconds(ep.runtime);
    const posSec = nextCompleted ? durSec : 0;
    const updated: WatchProgress = {
      ott,
      contentId: ep.id,
      titleId: detail.id,
      seasonId: selectedSeasonId,
      title: detail.title,
      epLabel: `S${sNum} E${epNum}`,
      epTitle: ep.title,
      poster: detail.poster,
      backdrop: ep.still || detail.backdrop || detail.poster,
      positionSec: posSec,
      durationSec: durSec,
      positionMs: Math.round(posSec * 1000),
      durationMs: Math.round(durSec * 1000),
      completed: nextCompleted,
      updatedAt: Math.floor(Date.now() / 1000),
    };
    setProgressMap((prev) => ({ ...prev, [ep.id]: updated }));
    try {
      await api.saveProgress(updated);
      onProgressChanged();
    } catch (e) {
      setProgressMap((prev) => {
        const reverted = { ...prev };
        if (existing) {
          reverted[ep.id] = existing;
        } else {
          delete reverted[ep.id];
        }
        return reverted;
      });
      onToast(formatUserError(e, `Failed to update watched status. Try again.`).summary);
    } finally {
      setTogglingWatchedIds((prev) => {
        const next = new Set(prev);
        next.delete(ep.id);
        return next;
      });
    }
  };

  const handleToggleWatchlist = async () => {
    if (togglingWatchlist) return;
    setTogglingWatchlist(true);
    const prev = inWatchlist;
    setInWatchlist(!prev);
    try {
      const added = await api.toggleWatchlist({
        ott,
        titleId: detail.id,
        kind: detail.type,
        title: detail.title,
        year: detail.year,
        poster: detail.poster,
        backdrop: detail.backdrop,
        addedAt: Math.floor(Date.now() / 1000),
      });
      setInWatchlist(added);
      onWatchlistChanged(added);
      if (added) onToast("Added to Watchlist");
    } catch (e) {
      setInWatchlist(prev);
      onToast(formatUserError(e, `Failed to update Watchlist. Try again.`).summary);
    } finally {
      setTogglingWatchlist(false);
    }
  };

  const pinnedSource =
    isAnime && effectiveSelectedProvider !== "auto" ? effectiveSelectedProvider : undefined;

  const openDownloadSheet = (contentId: string, epLabel: string, runtimeStr: string) => {
    setDownloadDraft([{ contentId, epLabel, runtimeStr }]);
  };

  const downloadableEpisodes = episodes.flatMap((ep, idx) => {
    const dl = downloadByContentId.get(ep.id);
    const taken = dl && dl.status !== "cancelled" && dl.status !== "failed";
    if (taken) return [];
    const num = ep.num || idx + 1;
    return [
      {
        contentId: ep.id,
        epLabel: `S${selectedSeason?.number || 1} E${num}`,
        runtimeStr: ep.runtime,
      },
    ];
  });

  const confirmDownload = (choice: DownloadChoice) => {
    if (!downloadDraft) return;
    const items = downloadDraft.map(({ contentId, epLabel, runtimeStr }) => ({
      ott,
      titleId: detail.id,
      contentId,
      title: detail.title,
      epLabel,
      poster: detail.poster,
      audioLang: settings.defaultAudioLang || "en",
      durationHintSec: parseRuntimeSeconds(runtimeStr),
      provider: pinnedSource,
    }));
    void onEnqueueDownloads(applyDownloadChoice(items, choice));
  };

  return (
    <div className="h-full flex flex-col overflow-hidden bg-[#08080a]">
      <header className="ios-header-bar shrink-0 border-b border-white/[0.065] pl-[calc(12px+env(safe-area-inset-left,0px))] pr-[calc(12px+env(safe-area-inset-right,0px))] pb-2 flex items-center justify-between gap-2 z-20">
        <button
          type="button"
          onClick={onBack}
          aria-label="Go back"
          className={`btn-press min-h-[44px] min-w-[44px] rounded-xl text-[#f4f4f6] flex items-center justify-center cursor-pointer ${FOCUS_RING}`}
        >
          <ArrowLeft className="h-5 w-5" aria-hidden="true" />
        </button>

        <span className="font-display text-[15px] font-semibold truncate flex-1 text-center">
          {detail.title}
        </span>

        <span className="w-[44px] shrink-0" aria-hidden="true" />
      </header>

      <div className="flex-1 overflow-y-auto scroll-touch pb-12">
        <div className="relative h-[min(260px,42dvh)] w-full overflow-hidden bg-[#0c0c10]">
          {isAnime ? (
            <AnimeArtwork proxyBaseUrl={proxyBaseUrl} wide={detail.backdrop} poster={detail.poster} eager />
          ) : !backdropFailed && (detail.backdrop || detail.poster) ? (
            <img
              src={proxyImg(proxyBaseUrl, detail.backdrop || detail.poster)}
              alt=""
              onError={() => setBackdropFailed(true)}
              className="w-full h-full object-cover object-top"
            />
          ) : (
            <div className="w-full h-full bg-gradient-to-br from-[#1b1b24] via-[#111115] to-[#08080a]" />
          )}
          <div className="absolute inset-0 bg-gradient-to-t from-[#08080a] via-[#08080a]/45 to-transparent" />
        </div>

        <div className="pl-[calc(16px+env(safe-area-inset-left,0px))] sm:pl-[calc(24px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] sm:pr-[calc(24px+env(safe-area-inset-right,0px))] -mt-12 relative space-y-5">
          <div className="space-y-2">
            <div className="flex flex-wrap items-center gap-x-2 gap-y-1 text-[13px] text-[#9b9ba8] tabular-nums">
              <OttBadge ott={ott} compact />
              {detail.year && (
                <>
                  <span aria-hidden="true" className="text-[#838391]">·</span>
                  <span>{detail.year}</span>
                </>
              )}
              {scoreBadge && (
                <>
                  <span aria-hidden="true" className="text-[#838391]">·</span>
                  <span
                    aria-label={scoreBadge.ariaLabel}
                    className="inline-flex items-center gap-1 text-[#f4f4f6]"
                  >
                    <Star className="h-3.5 w-3.5 fill-current text-[#e5a93b]" aria-hidden="true" />
                    <span>{scoreBadge.text}</span>
                  </span>
                </>
              )}
              {detail.rating && (
                <>
                  <span aria-hidden="true" className="text-[#838391]">·</span>
                  <span>{detail.rating}</span>
                </>
              )}
              {detail.runtime && (
                <>
                  <span aria-hidden="true" className="text-[#838391]">·</span>
                  <span>{detail.runtime}</span>
                </>
              )}
            </div>

            <h1 className="font-display text-[24px] font-semibold tracking-tight text-[#f4f4f6]">
              {detail.title}
            </h1>
          </div>

          <div className="flex items-center gap-2.5">
            <button
              type="button"
              disabled={primaryDisabled}
              onClick={handlePrimaryPlay}
              className={`btn-press flex-1 min-w-0 min-h-[48px] px-5 rounded-xl bg-[#f4f4f6] text-[#08080a] font-semibold text-[15px] inline-flex items-center justify-center gap-2 cursor-pointer disabled:opacity-50 disabled:cursor-not-allowed ${FOCUS_RING}`}
            >
              {isSeriesLoadingInitial ? (
                <Loader2 className="h-4.5 w-4.5 animate-spin shrink-0" aria-hidden="true" />
              ) : (
                <Play className="h-4.5 w-4.5 fill-current shrink-0" aria-hidden="true" />
              )}
              <span className="truncate">{primaryLabel}</span>
            </button>

            {detail.type === "movie" && downloadsEnabled && (() => {
              if (!movieDownload || movieDownload.status === "cancelled") {
                return (
                  <button
                    type="button"
                    onClick={() => openDownloadSheet(detail.id, "", detail.runtime)}
                    aria-label={`Download ${detail.title}`}
                    className={`btn-press min-h-[48px] min-w-[48px] px-3.5 rounded-xl bg-[#111115] border border-white/[0.1] text-[13.5px] font-medium text-[#f4f4f6] inline-flex items-center justify-center gap-2 shrink-0 cursor-pointer ${FOCUS_RING}`}
                  >
                    <Download className="h-4 w-4 shrink-0" aria-hidden="true" />
                    <span className="hidden sm:inline">Download</span>
                  </button>
                );
              }
              const moviePres = getDownloadRowPresentation(movieDownload);
              if (movieDownload.status === "completed" && movieDownload.fileExists) {
                return (
                  <span
                    aria-label="Downloaded for offline playback"
                    className="min-h-[48px] px-3.5 rounded-xl bg-[#111115] border border-white/[0.08] text-[13px] text-emerald-300 inline-flex items-center gap-1.5 shrink-0"
                  >
                    <HardDrive className="h-4 w-4 shrink-0" aria-hidden="true" />
                    <span className="sm:hidden">Saved</span>
                    <span className="hidden sm:inline">Downloaded</span>
                  </span>
                );
              }
              if (moviePres.needsOtp) {
                return (
                  <button
                    type="button"
                    onClick={() => (onOpenOtp ? onOpenOtp() : void onResumeDownload(movieDownload.id))}
                    aria-label={`Verify playback to resume ${detail.title}`}
                    className={`btn-press min-h-[48px] px-3.5 rounded-xl bg-[#e5a93b] text-[#08080a] text-[13px] font-semibold inline-flex items-center gap-1.5 shrink-0 cursor-pointer ${FOCUS_RING}`}
                  >
                    <KeyRound className="h-4 w-4 shrink-0" aria-hidden="true" />
                    <span>Verify</span>
                  </button>
                );
              }
              if (movieDownload.status === "downloading" || movieDownload.status === "queued") {
                return (
                  <button
                    type="button"
                    onClick={() => void onPauseDownload(movieDownload.id)}
                    aria-label={`Pause download for ${detail.title}, ${moviePres.statusLabel}`}
                    className={`btn-press min-h-[48px] px-3.5 rounded-xl bg-[#111115] border border-white/[0.1] text-[13px] text-[#f4f4f6] inline-flex items-center gap-1.5 shrink-0 cursor-pointer ${FOCUS_RING}`}
                  >
                    <Pause className="h-4 w-4 shrink-0" aria-hidden="true" />
                    <span className="font-mono-num tabular-nums">
                      {movieDownload.status === "queued" && movieDownload.progress <= 0
                        ? "Queued"
                        : `${Math.round(movieDownload.progress)}%`}
                    </span>
                  </button>
                );
              }
              if (movieDownload.status === "paused") {
                return (
                  <button
                    type="button"
                    onClick={() => void onResumeDownload(movieDownload.id)}
                    aria-label={`Resume download for ${detail.title}`}
                    className={`btn-press min-h-[48px] px-3.5 rounded-xl bg-[#111115] border border-white/[0.1] text-[13px] text-[#f4f4f6] inline-flex items-center gap-1.5 shrink-0 cursor-pointer ${FOCUS_RING}`}
                  >
                    <Play className="h-4 w-4 fill-current shrink-0" aria-hidden="true" />
                    <span>Resume</span>
                  </button>
                );
              }
              return (
                <button
                  type="button"
                  onClick={() => void onResumeDownload(movieDownload.id)}
                  aria-label={`${moviePres.primaryActionLabel} ${detail.title}`}
                  className={`btn-press min-h-[48px] px-3.5 rounded-xl bg-[#111115] border border-rose-400/35 text-[13px] font-medium text-rose-200 inline-flex items-center gap-1.5 shrink-0 cursor-pointer ${FOCUS_RING}`}
                >
                  <RotateCw className="h-4 w-4 shrink-0" aria-hidden="true" />
                  <span>{moviePres.isMissingFile ? "Redownload" : "Retry"}</span>
                </button>
              );
            })()}

            <button
              type="button"
              disabled={togglingWatchlist}
              onClick={() => void handleToggleWatchlist()}
              aria-label={inWatchlist ? "Remove from Watchlist" : "Add to Watchlist"}
              aria-pressed={inWatchlist}
              className={`btn-press min-h-[48px] min-w-[48px] rounded-xl border flex items-center justify-center shrink-0 cursor-pointer disabled:opacity-60 ${FOCUS_RING} ${
                inWatchlist
                  ? "bg-[#e5a93b]/15 border-[#e5a93b]/45 text-[#e5a93b]"
                  : "bg-[#111115] border-white/[0.1] text-[#f4f4f6]"
              }`}
            >
              <Bookmark
                className={`h-5 w-5 ${inWatchlist ? "fill-current" : ""}`}
                aria-hidden="true"
              />
            </button>
          </div>

          {detail.type === "movie" &&
            downloadsEnabled &&
            movieDownload &&
            (downloadNeedsOtp(movieDownload) ||
              movieDownload.status === "failed" ||
              (movieDownload.status === "completed" && !movieDownload.fileExists)) && (
              <div
                role="status"
                className="rounded-xl bg-[#111115] border border-white/[0.08] px-3.5 py-2.5 flex items-center justify-between gap-3"
              >
                <p
                  className={`text-[12.5px] leading-snug break-words min-w-0 ${
                    downloadNeedsOtp(movieDownload) ? "text-amber-300" : "text-rose-200"
                  }`}
                >
                  {getDownloadRowPresentation(movieDownload).detailMessage ||
                    getDownloadRowPresentation(movieDownload).statusLabel}
                </p>
              </div>
            )}

          {detail.desc && (
            <p className="text-[14px] leading-[1.6] text-[#c8c8d2] max-w-[68ch]">{detail.desc}</p>
          )}

          {detail.genres.length > 0 && <GenrePills genres={detail.genres} />}

          {detail.type === "movie" && (
            <CastStrip cast={cast} proxyBaseUrl={proxyBaseUrl} className="pt-1" />
          )}

          {detail.type === "series" && (
            <section className="space-y-3 pt-1">
              <div className="flex flex-wrap items-center justify-between gap-2 border-b border-white/[0.065] pb-3">
                <div className="flex items-baseline gap-2">
                  <h2 className="font-display text-[17px] font-semibold">Episodes</h2>
                  <span className="tabular-nums text-[12.5px] text-[#838391]">
                    {isAnime && releasedEpisodes > 0 ? releasedEpisodes : episodes.length}
                  </span>
                </div>

                <div className="flex flex-wrap items-center gap-2">
                  {downloadsEnabled && downloadableEpisodes.length > 1 && (
                    <button
                      type="button"
                      disabled={loadingSeason || jumpingEpisode}
                      onClick={() => setDownloadDraft(downloadableEpisodes)}
                      className={`btn-press min-h-[44px] px-3 rounded-lg bg-white/[0.07] text-[#f4f4f6] text-[12.5px] font-medium inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50 ${FOCUS_RING}`}
                    >
                      <Download className="h-3.5 w-3.5" aria-hidden="true" />
                      <span className="tabular-nums">Download {downloadableEpisodes.length}</span>
                    </button>
                  )}
                  {isAnime && (
                    <div
                      role="group"
                      aria-label="Audio edition for this title"
                      className="flex items-center bg-[#111115] border border-white/[0.08] rounded-lg p-0.5 gap-0.5 shrink-0"
                    >
                      {(
                        [
                          { id: "sub", label: "Sub" },
                          { id: "dub", label: "Dub" },
                        ] as const
                      ).map((opt) => {
                        const active = activeAnimeAudio === opt.id;
                        return (
                          <button
                            key={opt.id}
                            type="button"
                            aria-pressed={active}
                            disabled={loadingSeason || jumpingEpisode}
                            onClick={() => void handleSwitchTitleAudio(opt.id)}
                            className={`btn-press min-h-[40px] min-w-[48px] px-2.5 rounded-md text-[13px] font-medium cursor-pointer disabled:opacity-50 ${FOCUS_RING} ${
                              active
                                ? "bg-[#f4f4f6] text-[#08080a] font-semibold"
                                : "text-[#9b9ba8]"
                            }`}
                          >
                            {opt.label}
                          </button>
                        );
                      })}
                    </div>
                  )}

                  {detail.seasons.length > 4 ? (
                  <Select
                    ariaLabel="Select season"
                    value={selectedSeason?.id || selectedSeasonId}
                    onChange={(id) => void handleSelectSeason(id)}
                    minWidth={156}
                    className="ios-select"
                    options={detail.seasons.map((s) => ({
                      value: s.id,
                      label: s.label,
                      hint: s.episodes > 0 ? `${s.episodes} eps` : undefined,
                    }))}
                  />
                ) : detail.seasons.length > 1 || !isAnime ? (
                  <div role="group" aria-label="Seasons" className="flex flex-wrap gap-1.5">
                    {detail.seasons.map((s, index) => {
                      const active = (selectedSeason?.id || selectedSeasonId) === s.id;
                      return (
                        <button
                          key={s.id}
                          type="button"
                          aria-pressed={active}
                          aria-label={s.label}
                          onClick={() => void handleSelectSeason(s.id)}
                          className={`btn-press min-h-[44px] px-3.5 rounded-lg text-[13px] font-medium cursor-pointer ${FOCUS_RING} ${
                            active
                              ? "bg-[#f4f4f6] text-[#08080a] font-semibold"
                              : "bg-[#111115] border border-white/[0.08] text-[#9b9ba8]"
                          }`}
                        >
                          {distinctSeasonLabels ? seasonLabels[index] : s.label}
                        </button>
                      );
                    })}
                  </div>
                ) : null}
                </div>
              </div>

              {isAnime && (releasedEpisodes > 1 || animeProviderOptions.length > 0) && (
                <div className="space-y-2">
                  <div className="flex flex-wrap items-center justify-between gap-2.5">
                    {releasedEpisodes > 1 && (
                      <form
                        onSubmit={(e) => void handleEpisodeJumpSubmit(e)}
                        noValidate
                        className="flex min-w-0 flex-1 items-center gap-1.5"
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
                          className={`min-h-[44px] min-w-0 w-full flex-1 px-3 rounded-xl bg-[#111115] border font-mono-num tabular-nums text-base text-[#f4f4f6] placeholder:text-[#838391] focus:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60 ${
                            episodeJumpError
                              ? "border-rose-400/60"
                              : "border-white/[0.1] focus:border-white/[0.22]"
                          }`}
                        />
                        <button
                          type="submit"
                          disabled={jumpingEpisode || loadingSeason}
                          aria-label="Jump to episode"
                          className={`btn-press min-h-[44px] px-4 rounded-xl bg-[#1a1a22] border border-white/[0.1] text-[13.5px] font-medium text-[#f4f4f6] inline-flex items-center justify-center gap-1.5 cursor-pointer disabled:opacity-50 ${FOCUS_RING}`}
                        >
                          {jumpingEpisode && (
                            <Loader2 className="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                          )}
                          <span>Jump</span>
                        </button>
                      </form>
                    )}

                    {animeProviderOptions.length > 0 && (
                      <div className="flex items-center gap-2 w-full justify-between sm:w-auto sm:ml-auto">
                        <span className="text-[12px] text-[#838391]">Source</span>
                        <Select
                          ariaLabel="Select anime stream source"
                          value={effectiveSelectedProvider}
                          onChange={(val) => setSelectedProvider(val)}
                          minWidth={148}
                          className="ios-select"
                          options={animeProviderOptions}
                        />
                      </div>
                    )}
                  </div>

                  {episodeJumpError && (
                    <p id={jumpErrorId} role="alert" className="text-[12.5px] text-rose-300">
                      {episodeJumpError}
                    </p>
                  )}
                  <span className="sr-only" role="status" aria-live="polite">
                    {episodeJumpStatus}
                  </span>
                </div>
              )}

              {loadedMinPage > 1 && episodes.length > 0 && (
                <div className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 rounded-xl bg-[#111115] border border-white/[0.075] text-[12px] text-[#9b9ba8]">
                  <span className="font-mono-num tabular-nums">
                    Ep {episodes[0].num}–{episodes[episodes.length - 1].num}
                    {releasedEpisodes > 0 ? ` of ${releasedEpisodes}` : ""}
                  </span>
                  <div className="flex items-center gap-2">
                    <button
                      type="button"
                      disabled={loadingSeason || jumpingEpisode}
                      aria-label="Load earlier episodes"
                      onClick={() => void handleLoadEarlierEpisodes()}
                      className={`btn-press min-h-[44px] px-3 rounded-lg bg-white/[0.07] text-[#f4f4f6] text-[12.5px] font-medium cursor-pointer disabled:opacity-50 ${FOCUS_RING}`}
                    >
                      Earlier
                    </button>
                    <button
                      type="button"
                      disabled={loadingSeason || jumpingEpisode}
                      aria-label="Back to episode 1"
                      onClick={() => void handleSelectSeason(selectedSeasonId)}
                      className={`btn-press min-h-[44px] px-3 rounded-lg bg-white/[0.05] text-[#c8c8d2] text-[12.5px] font-medium cursor-pointer disabled:opacity-50 ${FOCUS_RING}`}
                    >
                      Ep 1
                    </button>
                  </div>
                </div>
              )}

              {seasonError && (
                <div
                  role="alert"
                  className="rounded-xl bg-rose-500/10 border border-rose-400/25 px-3.5 py-3 flex flex-wrap items-center justify-between gap-3"
                >
                  <p className="text-[12.5px] text-rose-200 min-w-0 break-words flex-1">
                    {seasonError.message}
                  </p>
                  <button
                    type="button"
                    disabled={loadingSeason || jumpingEpisode}
                    onClick={handleRetrySeasonError}
                    className={`btn-press shrink-0 min-h-[44px] px-3.5 rounded-lg bg-[#f4f4f6] text-[#08080a] text-[12.5px] font-semibold cursor-pointer disabled:opacity-50 ${FOCUS_RING}`}
                  >
                    Retry
                  </button>
                </div>
              )}

              {loadingSeason && episodes.length === 0 ? (
                <div className="space-y-2.5" aria-busy="true">
                  <span className="sr-only" role="status" aria-live="polite">
                    Loading episodes…
                  </span>
                  {[0, 1, 2].map((i) => (
                    <div key={i} className="h-24 rounded-xl skeleton-shimmer" />
                  ))}
                </div>
              ) : isUnreleasedAnime ? (
                <div className="rounded-xl bg-[#111115] border border-white/[0.075] px-4 py-6 text-center space-y-1">
                  <div className="text-[14px] font-medium text-[#f4f4f6]">Not yet aired</div>
                  <p className="text-[12.5px] text-[#838391]">
                    Released episodes will appear here automatically once this title airs.
                  </p>
                </div>
              ) : episodes.length === 0 ? (
                !seasonError && !episodeJumpError ? (
                  <div className="rounded-xl bg-[#111115] border border-white/[0.075] px-4 py-6 text-center space-y-3">
                    <div className="space-y-1">
                      <div className="text-[14px] font-medium text-[#f4f4f6]">
                        No episodes available
                      </div>
                      <p className="text-[12.5px] text-[#838391]">
                        Episodes for this season couldn’t be found yet.
                      </p>
                    </div>
                    {selectedSeasonId && (
                      <button
                        type="button"
                        disabled={loadingSeason || jumpingEpisode}
                        onClick={() => void handleSelectSeason(selectedSeasonId)}
                        className={`btn-press min-h-[44px] px-4 rounded-xl bg-white/[0.08] border border-white/[0.1] text-[13px] font-medium text-[#f4f4f6] inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50 ${FOCUS_RING}`}
                      >
                        <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
                        <span>Reload episodes</span>
                      </button>
                    )}
                  </div>
                ) : !seasonError && selectedSeasonId ? (
                  <div className="flex justify-center py-2">
                    <button
                      type="button"
                      disabled={loadingSeason || jumpingEpisode}
                      onClick={() => void handleSelectSeason(selectedSeasonId)}
                      className={`btn-press min-h-[44px] px-4 rounded-xl bg-white/[0.08] border border-white/[0.1] text-[13px] font-medium text-[#f4f4f6] inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50 ${FOCUS_RING}`}
                    >
                      <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
                      <span>Reload episodes</span>
                    </button>
                  </div>
                ) : null
              ) : (
                <div className="divide-y divide-white/[0.06] rounded-xl bg-[#111115] border border-white/[0.075] overflow-hidden">
                  {episodes.map((ep, idx) => {
                    const epProg = progressMap[ep.id];
                    const { positionMs, durationMs } = epProg
                      ? resolveWatchProgressMs(epProg)
                      : { positionMs: 0, durationMs: 0 };
                    const pct = durationMs > 0 ? Math.min(100, (positionMs / durationMs) * 100) : 0;
                    const watched = epProg ? isWatchProgressCompleted(epProg) : false;
                    const dl = downloadByContentId.get(ep.id);
                    const isOffline = dl?.status === "completed" && dl.fileExists;
                    const sNum = selectedSeason?.number || 1;
                    const epNum = ep.num || idx + 1;
                    const isHighlighted = highlightedEpisodeNum === epNum;
                    const isTogglingWatched = togglingWatchedIds.has(ep.id);
                    const epLabelText = ep.title || `Episode ${epNum}`;
                    const epPlayAria = `Play episode ${epNum}${ep.title ? `, ${ep.title}` : ""}${ep.runtime ? `, ${ep.runtime}` : ""}${watched ? ", watched" : ""}${isOffline ? ", available offline" : ""}`;

                    return (
                      <div
                        key={ep.id}
                        ref={(el) => {
                          if (el) episodeRowRefs.current.set(epNum, el);
                          else episodeRowRefs.current.delete(epNum);
                        }}
                        data-episode-num={epNum}
                        className={`p-3 flex flex-col sm:flex-row sm:items-center gap-2.5 sm:gap-3 transition-colors ${
                          isHighlighted ? "bg-[#e5a93b]/[0.09] ring-1 ring-inset ring-[#e5a93b]/45" : ""
                        }`}
                      >
                        <button
                          ref={(el) => {
                            if (el) episodeActionRefs.current.set(epNum, el);
                            else episodeActionRefs.current.delete(epNum);
                          }}
                          type="button"
                          aria-label={epPlayAria}
                          onClick={() => handlePlayEpisode(ep, idx)}
                          className={`flex-1 min-w-0 min-h-[44px] flex items-center gap-3 text-left cursor-pointer rounded-lg ${FOCUS_RING}`}
                        >
                          <div className="relative w-[34%] max-w-[144px] aspect-video shrink-0 rounded-lg overflow-hidden border border-white/[0.08]">
                            {isAnime ? (
                              <AnimeArtwork proxyBaseUrl={proxyBaseUrl} wide={ep.still || detail.backdrop}
                                poster={detail.poster} />
                            ) : (
                              <MediaImage
                                proxyBaseUrl={proxyBaseUrl}
                                src={ep.still || detail.backdrop || detail.poster}
                                alt=""
                                fallbackLabel={`E${epNum}`}
                              />
                            )}
                            <span
                              aria-hidden="true"
                              className="absolute inset-0 bg-black/25 flex items-center justify-center"
                            >
                              <span className="h-8 w-8 rounded-full bg-black/70 text-white flex items-center justify-center">
                                <Play className="h-3.5 w-3.5 fill-current translate-x-[0.5px]" />
                              </span>
                            </span>
                            {pct > 0 && (
                              <div
                                aria-hidden="true"
                                className="absolute bottom-0 inset-x-0 h-[3px] bg-white/20 overflow-hidden"
                              >
                                <div
                                  className="h-full w-full bg-[#e5a93b] progress-bar-fill"
                                  style={{ transform: `scaleX(${pct / 100})` }}
                                />
                              </div>
                            )}
                          </div>

                          <div className="flex-1 min-w-0 space-y-1">
                            <div className="flex flex-wrap items-baseline gap-x-1.5">
                              <span className="tabular-nums text-[12px] text-[#9b9ba8] shrink-0 mt-0.5">
                                E{String(epNum).padStart(2, "0")}
                              </span>
                              <span className="text-[14px] font-medium break-words text-[#f4f4f6] line-clamp-2">
                                {epLabelText}
                              </span>
                            </div>
                            <div className="flex flex-wrap items-center gap-2 text-[11.5px] text-[#838391]">
                              {ep.runtime && <span className="tabular-nums">{ep.runtime}</span>}
                              {watched && (
                                <span className="inline-flex items-center gap-0.5 text-emerald-300">
                                  <Check className="h-3 w-3" aria-hidden="true" />
                                  Watched
                                </span>
                              )}
                              {isOffline && (
                                <span className="inline-flex items-center gap-0.5 text-[#d4d4dc]">
                                  <HardDrive className="h-3 w-3" aria-hidden="true" />
                                  Offline
                                </span>
                              )}
                              {!isOffline &&
                                downloadsEnabled &&
                                dl &&
                                (downloadNeedsOtp(dl) ||
                                  dl.status === "failed" ||
                                  (dl.status === "completed" && !dl.fileExists)) && (
                                  <span
                                    className={`inline-flex items-center gap-1 break-words ${
                                      downloadNeedsOtp(dl) ? "text-amber-300" : "text-rose-300"
                                    }`}
                                  >
                                    {getDownloadRowPresentation(dl).statusLabel}
                                  </span>
                                )}
                            </div>
                            {!isOffline &&
                              downloadsEnabled &&
                              dl &&
                              (downloadNeedsOtp(dl) ||
                                dl.status === "failed" ||
                                (dl.status === "completed" && !dl.fileExists)) && (
                                <p className="text-[11.5px] text-[#c8c8d2] leading-snug line-clamp-2 break-words">
                                  {getDownloadRowPresentation(dl).detailMessage}
                                </p>
                              )}
                          </div>
                        </button>

                        <div className="flex items-center justify-end gap-1.5 sm:gap-1 shrink-0 pt-1 sm:pt-0 border-t border-white/[0.05] sm:border-t-0">
                          <button
                            type="button"
                            disabled={isTogglingWatched}
                            aria-pressed={watched}
                            onClick={() => void handleToggleWatched(ep, idx)}
                            aria-label={
                              watched
                                ? `Mark episode ${epNum} as unwatched`
                                : `Mark episode ${epNum} as watched`
                            }
                            className={`btn-press min-h-[44px] min-w-[44px] rounded-lg flex items-center justify-center text-[#838391] cursor-pointer disabled:opacity-50 ${FOCUS_RING}`}
                          >
                            {watched ? (
                              <CheckCircle2
                                className="h-4.5 w-4.5 text-emerald-400"
                                aria-hidden="true"
                              />
                            ) : (
                              <Circle className="h-4.5 w-4.5" aria-hidden="true" />
                            )}
                          </button>

                          {downloadsEnabled && (() => {
                            const epAudio = isAnime
                              ? getAnimeAudioFromIds(ep.id, selectedSeasonId) ?? activeAnimeAudio
                              : null;
                            const epDlLabel = epAudio
                              ? `S${sNum} E${epNum} ${getAnimeAudioLabel(epAudio, true)}`
                              : `S${sNum} E${epNum}`;
                            if (isOffline) return null;
                            if (!dl || dl.status === "cancelled") {
                              return (
                                <button
                                  type="button"
                                  onClick={() => openDownloadSheet(ep.id, `S${sNum} E${epNum}`, ep.runtime)}
                                  aria-label={`Download ${epDlLabel}`}
                                  className={`btn-press min-h-[44px] min-w-[44px] rounded-lg px-3 gap-2 bg-white/[0.07] flex items-center justify-center text-[#f4f4f6] cursor-pointer ${FOCUS_RING}`}
                                >
                                  <Download className="h-4.5 w-4.5" aria-hidden="true" />
                                  <span className="text-[13px] font-medium sm:hidden">Download</span>
                                </button>
                              );
                            }
                            const epPres = getDownloadRowPresentation(dl);
                            if (epPres.needsOtp) {
                              return (
                                <button
                                  type="button"
                                  onClick={() => (onOpenOtp ? onOpenOtp() : void onResumeDownload(dl.id))}
                                  aria-label={`Verify playback to resume ${epDlLabel}`}
                                  className={`btn-press min-h-[44px] min-w-[44px] rounded-lg bg-[#e5a93b]/18 flex items-center justify-center text-[#e5a93b] cursor-pointer ${FOCUS_RING}`}
                                >
                                  <KeyRound className="h-4.5 w-4.5" aria-hidden="true" />
                                </button>
                              );
                            }
                            if (dl.status === "downloading" || dl.status === "queued") {
                              return (
                                <button
                                  type="button"
                                  onClick={() => void onPauseDownload(dl.id)}
                                  aria-label={`Pause download for ${epDlLabel}, ${epPres.statusLabel}`}
                                  className={`btn-press min-h-[44px] min-w-[44px] rounded-lg flex items-center justify-center text-[#e5a93b] cursor-pointer ${FOCUS_RING}`}
                                >
                                  <span className="tabular-nums text-[11.5px]">
                                    {dl.status === "queued" && dl.progress <= 0
                                      ? "Queued"
                                      : `Pause · ${Math.round(dl.progress)}%`}
                                  </span>
                                </button>
                              );
                            }
                            if (dl.status === "paused") {
                              return (
                                <button
                                  type="button"
                                  onClick={() => void onResumeDownload(dl.id)}
                                  aria-label={`Resume download for ${epDlLabel}`}
                                  className={`btn-press min-h-[44px] min-w-[44px] rounded-lg flex items-center justify-center text-[#f4f4f6] cursor-pointer ${FOCUS_RING}`}
                                >
                                  <Play className="h-4 w-4 fill-current" aria-hidden="true" />
                                </button>
                              );
                            }
                            return (
                              <button
                                type="button"
                                onClick={() => void onResumeDownload(dl.id)}
                                aria-label={`${epPres.primaryActionLabel} ${epDlLabel}`}
                                className={`btn-press min-h-[44px] min-w-[44px] rounded-lg flex items-center justify-center text-rose-300 cursor-pointer ${FOCUS_RING}`}
                              >
                                <RotateCw className="h-4 w-4" aria-hidden="true" />
                              </button>
                            );
                          })()}
                        </div>
                      </div>
                    );
                  })}
                </div>
              )}

              {nextPage && (
                <button
                  type="button"
                  disabled={loadingSeason || jumpingEpisode}
                  onClick={() => void handleLoadMoreEpisodes()}
                  className={`btn-press w-full min-h-[44px] rounded-xl bg-[#111115] border border-white/[0.08] text-[13.5px] font-medium text-[#d4d4dc] inline-flex items-center justify-center gap-2 cursor-pointer disabled:opacity-50 ${FOCUS_RING}`}
                >
                  {loadingSeason && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}
                  <span>Load more episodes</span>
                </button>
              )}
            </section>
          )}

          {displayMoreDetails.length > 0 && <DetailFacts facts={displayMoreDetails} />}

          {detail.suggest.length > 0 && (
            <section className="space-y-3 pt-1">
              <h2 className="font-display text-[17px] font-semibold">More Like This</h2>
              <div className="flex gap-3 overflow-x-auto no-scrollbar pb-1">
                {detail.suggest.map((item) => (
                  <PosterCard
                    key={`${item.ott}-${item.id}`}
                    item={item}
                    proxyBaseUrl={proxyBaseUrl}
                    vertical={usesPosterArt(item.ott) || isPortraitPosterUrl(item.poster)}
                    onSelect={onOpenTitle}
                  />
                ))}
              </div>
            </section>
          )}

          {detail.type === "series" && (
            <CastStrip cast={cast} proxyBaseUrl={proxyBaseUrl} className="pt-1" />
          )}
        </div>
      </div>

      <DownloadSheet
        target={
          downloadDraft
            ? {
                ott,
                titleId: detail.id,
                contentId: downloadDraft[0].contentId,
                episodeCount: downloadDraft.length,
                provider: pinnedSource,
              }
            : null
        }
        title={downloadDraft && downloadDraft.length > 1 ? "episodes" : detail.title}
        subtitle={
          downloadDraft && downloadDraft.length > 1
            ? `${detail.title} · ${downloadDraft[0].epLabel}–${downloadDraft[downloadDraft.length - 1].epLabel}`
            : downloadDraft?.[0].epLabel || undefined
        }
        defaultLanguages={settings.downloadAudioLangs}
        onConfirm={confirmDownload}
        onClose={() => setDownloadDraft(null)}
      />
    </div>
  );
}
