import { useEffect, useId, useMemo, useRef, useState, type FormEvent } from "react";
import {
  ArrowLeft,
  Bookmark,
  Check,
  CheckCircle2,
  Circle,
  Download,
  HardDrive,
  Loader2,
  Pause,
  Play,
  Star,
} from "lucide-react";
import {
  canStartDownloads,
  DEFAULT_ANIME_PROVIDER_OPTIONS,
  filterAnimeProvidersForAudio,
  findSeasonForSelection,
  formatTime,
  getAnimeAudioFromIds,
  getAnimeAudioLabel,
  getReleasedEpisodeCount,
  isAnimeOtt,
  isWatchProgressCompleted,
  parseRuntimeSeconds,
  pickInitialSeasonId,
  providersToOptions,
  proxyImg,
  remapAnimeEpisodesAudio,
  resolveAnimePreferences,
  resolveSeasonEditionId,
  resolveWatchProgressMs,
  switchAnimeSeasonAudio,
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
  DetailFacts,
  filterNonImdbDetailFacts,
  GenrePills,
  MediaImage,
  OttBadge,
  PosterCard,
  resolveTitleScoreBadge,
  Select,
  useTitleImdbRating,
} from "@mirror/ui";
import { api } from "../api";
import { isPortraitPosterUrl } from "../layout";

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
  onEnqueueDownload: (req: EnqueueDownloadRequest) => Promise<void>;
  onPauseDownload: (id: string) => Promise<void>;
  onResumeDownload: (id: string) => Promise<void>;
  onWatchlistChanged: () => void;
  onProgressChanged: () => void;
  onToast: (msg: string) => void;
}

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
  onEnqueueDownload,
  onPauseDownload,
  onResumeDownload,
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
  const [loadingSeason, setLoadingSeason] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [inWatchlist, setInWatchlist] = useState(false);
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
  const [jumpingEpisode, setJumpingEpisode] = useState(false);
  const [highlightedEpisodeNum, setHighlightedEpisodeNum] = useState<number | null>(null);
  const [jumpScrollSeq, setJumpScrollSeq] = useState(0);
  const seasonReqRef = useRef(0);
  const jumpInputId = useId();
  const jumpErrorId = useId();
  const jumpInputRef = useRef<HTMLInputElement | null>(null);
  const episodeRowRefs = useRef<Map<number, HTMLDivElement>>(new Map());
  const episodeActionRefs = useRef<Map<number, HTMLButtonElement>>(new Map());

  const isAnime = isAnimeOtt(ott);
  const downloadsEnabled = !isAnime && canStartDownloads(capabilities, false);
  const preferredAnimeAudio = resolveAnimePreferences(settings).audioEdition;
  const prevPreferredAudioRef = useRef<AnimeAudioEdition>(preferredAnimeAudio);
  const fetchedTitleImdb = useTitleImdbRating(bundle?.detail ?? null, api.getTitleImdbRating);

  useEffect(() => {
    setSelectedProvider(resolveAnimePreferences(settings).provider);
  }, [settings]);

  useEffect(() => {
    if (prevPreferredAudioRef.current === preferredAnimeAudio) return;
    prevPreferredAudioRef.current = preferredAnimeAudio;
    if (!isAnime) return;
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

  const downloadByContentId = useMemo(() => {
    const map = new Map<string, DownloadRecord>();
    for (const d of downloads) {
      if (d.ott === ott && d.titleId === titleId) {
        map.set(d.contentId, d);
      }
    }
    return map;
  }, [downloads, ott, titleId]);

  useEffect(() => {
    let cancelled = false;
    seasonReqRef.current += 1;
    setLoading(true);
    setError(null);
    setBundle(null);
    setSeriesCta(null);
    setEpisodes([]);
    setSelectedSeasonId("");
    setNextPage(null);
    setProgressMap({});
    setLoadingSeason(false);
    setInWatchlist(false);
    setBackdropFailed(false);
    setLoadedMinPage(1);
    setEpisodeJumpInput("");
    setEpisodeJumpError(null);
    setEpisodeJumpStatus("");
    setJumpingEpisode(false);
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
          let initSeasonId = pickInitialSeasonId(
            res.detail.seasons,
            res.progress,
            res.detail.seasonId,
          );
          if (isAnime && Object.keys(res.progress).length === 0) {
            const prefAudio = resolveAnimePreferences(settings).audioEdition;
            const targetSeason =
              findSeasonForSelection(res.detail.seasons, res.detail.seasonId) ??
              findSeasonForSelection(res.detail.seasons, initSeasonId) ??
              res.detail.seasons[0];
            if (targetSeason) {
              initSeasonId = resolveSeasonEditionId(targetSeason, prefAudio, ott);
            } else if (initSeasonId) {
              initSeasonId = switchAnimeSeasonAudio(initSeasonId, prefAudio) ?? initSeasonId;
            }
          }
          setSelectedSeasonId(initSeasonId);
          if (initSeasonId === res.detail.seasonId && res.detail.episodes) {
            setEpisodes(res.detail.episodes.items);
            setNextPage(res.detail.episodes.nextPage);
          } else if (initSeasonId) {
            const initReqId = ++seasonReqRef.current;
            setLoadingSeason(true);
            try {
              const page = await api.getSeason(ott, initSeasonId, 1);
              if (!cancelled && seasonReqRef.current === initReqId) {
                setEpisodes(page.items);
                setNextPage(page.nextPage);
              }
            } finally {
              if (!cancelled && seasonReqRef.current === initReqId) {
                setLoadingSeason(false);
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
      seasonReqRef.current += 1;
    };
  }, [ott, titleId]);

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

  const handleSelectSeason = async (seasonId: string) => {
    const resolvedId = isAnime
      ? switchAnimeSeasonAudio(seasonId, activeAnimeAudio) ?? seasonId
      : seasonId;
    setSelectedSeasonId(resolvedId);
    setEpisodes([]);
    setNextPage(null);
    setLoadedMinPage(1);
    setEpisodeJumpInput("");
    setEpisodeJumpError(null);
    setEpisodeJumpStatus("");
    setJumpingEpisode(false);
    setHighlightedEpisodeNum(null);
    const reqId = ++seasonReqRef.current;
    setLoadingSeason(true);
    try {
      const page = await api.getSeason(ott, resolvedId, 1);
      if (seasonReqRef.current === reqId) {
        setEpisodes(page.items);
        setNextPage(page.nextPage);
      }
    } catch (e) {
      if (seasonReqRef.current === reqId) {
        onToast(`Failed to load season: ${String(e)}`);
      }
    } finally {
      if (seasonReqRef.current === reqId) setLoadingSeason(false);
    }
  };

  const handleLoadEarlierEpisodes = async () => {
    if (loadedMinPage <= 1 || !selectedSeasonId || loadingSeason || jumpingEpisode) return;
    const prevPage = loadedMinPage - 1;
    const reqId = ++seasonReqRef.current;
    setLoadingSeason(true);
    try {
      const page = await api.getSeason(ott, selectedSeasonId, prevPage);
      if (seasonReqRef.current === reqId) {
        setEpisodes((prev) => {
          const seen = new Set(page.items.map((item) => item.id));
          return [...page.items, ...prev.filter((item) => !seen.has(item.id))];
        });
        setLoadedMinPage(prevPage);
      }
    } catch (e) {
      if (seasonReqRef.current === reqId) {
        onToast(`Failed to load earlier episodes: ${String(e)}`);
      }
    } finally {
      if (seasonReqRef.current === reqId) setLoadingSeason(false);
    }
  };

  const handleLoadMoreEpisodes = async () => {
    if (!nextPage || !selectedSeasonId || loadingSeason) return;
    const reqId = ++seasonReqRef.current;
    setLoadingSeason(true);
    try {
      const page = await api.getSeason(ott, selectedSeasonId, nextPage);
      if (seasonReqRef.current === reqId) {
        setEpisodes((prev) => {
          const seen = new Set(prev.map((item) => item.id));
          return [...prev, ...page.items.filter((item) => !seen.has(item.id))];
        });
        setNextPage(page.nextPage);
      }
    } catch (e) {
      if (seasonReqRef.current === reqId) {
        onToast(`Failed to load more episodes: ${String(e)}`);
      }
    } finally {
      if (seasonReqRef.current === reqId) setLoadingSeason(false);
    }
  };

  if (loading) {
    return (
      <div className="h-full flex items-center justify-center">
        <Loader2 className="h-6 w-6 animate-spin text-[#9b9ba8]" />
      </div>
    );
  }

  if (error || !bundle) {
    return (
      <div className="h-full flex flex-col items-center justify-center gap-3 p-6 text-center">
        <p className="text-[14px] text-[#c8c8d2]">{error || "Title unavailable"}</p>
        <button
          type="button"
          onClick={onBack}
          className="btn-press min-h-[44px] px-4 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13.5px] font-semibold cursor-pointer"
        >
          Back
        </button>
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
    if (!isAnime || !selectedSeasonId || jumpingEpisode) return;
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

    const reqId = ++seasonReqRef.current;
    setJumpingEpisode(true);
    try {
      const page = await api.getSeason(ott, selectedSeasonId, validation.page);
      if (seasonReqRef.current !== reqId) return;
      if (!page.items.some((ep) => ep.num === validation.episodeNumber)) {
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
      if (seasonReqRef.current === reqId) {
        setEpisodeJumpError(`Couldn't load episode ${validation.episodeNumber}: ${String(err)}`);
        setEpisodeJumpStatus("");
      }
    } finally {
      if (seasonReqRef.current === reqId) {
        setJumpingEpisode(false);
      }
    }
  };

  const ctaAnimeAudio = isAnime
    ? getAnimeAudioFromIds(seriesCta?.contentId, seriesCta?.seasonId || selectedSeasonId) ??
      activeAnimeAudio
    : null;
  const ctaAudioSuffix = ctaAnimeAudio ? ` · ${getAnimeAudioLabel(ctaAnimeAudio, true)}` : "";

  const basePrimaryLabel =
    detail.type === "series"
      ? seriesCta?.label || "Play S1 · E1"
      : movieStartSec > 5
        ? `Resume (${formatTime(movieStartSec)})`
        : "Play";
  const primaryLabel = isUnreleasedAnime
    ? "Not yet aired"
    : isAnime
      ? `${basePrimaryLabel}${ctaAudioSuffix}`
      : basePrimaryLabel;
  const pinnedAnimeProvider = isAnime ? effectiveSelectedProvider : undefined;

  const handlePrimaryPlay = () => {
    if (isUnreleasedAnime) return;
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
      onToast(`Failed to update watched status: ${String(e)}`);
    }
  };

  const handleToggleWatchlist = async () => {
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
      onWatchlistChanged();
      onToast(added ? "Added to Watchlist" : "Removed from Watchlist");
    } catch (e) {
      setInWatchlist(prev);
      onToast(`Failed to update Watchlist: ${String(e)}`);
    }
  };

  const queueDownload = (contentId: string, epLabel: string, runtimeStr: string) => {
    void onEnqueueDownload({
      ott,
      titleId: detail.id,
      contentId,
      title: detail.title,
      epLabel,
      poster: detail.poster,
      quality: "best",
      audioLang: bundle.trackPref?.audioLang || settings.defaultAudioLang || "en",
      durationHintSec: parseRuntimeSeconds(runtimeStr),
    });
  };

  return (
    <div className="h-full flex flex-col overflow-hidden bg-[#08080a]">
      <header className="ios-header-bar shrink-0 border-b border-white/[0.065] px-3 pb-2 flex items-center justify-between gap-2 z-20">
        <button
          type="button"
          onClick={onBack}
          aria-label="Go back"
          className="btn-press min-h-[44px] min-w-[44px] rounded-xl text-[#f4f4f6] flex items-center justify-center cursor-pointer"
        >
          <ArrowLeft className="h-5 w-5" />
        </button>

        <span className="font-display text-[15px] font-semibold truncate flex-1 text-center">
          {detail.title}
        </span>

        <span className="w-[44px] shrink-0" aria-hidden="true" />
      </header>

      <div className="flex-1 overflow-y-auto scroll-touch pb-12">
        <div className="relative h-[220px] sm:h-[260px] w-full overflow-hidden bg-[#0c0c10]">
          {!backdropFailed && (detail.backdrop || detail.poster) ? (
            <img
              src={proxyImg(proxyBaseUrl, detail.backdrop || detail.poster)}
              alt={detail.title}
              onError={() => setBackdropFailed(true)}
              className="w-full h-full object-cover object-top"
            />
          ) : (
            <div className="w-full h-full bg-gradient-to-br from-[#1b1b24] via-[#111115] to-[#08080a]" />
          )}
          <div className="absolute inset-0 bg-gradient-to-t from-[#08080a] via-[#08080a]/45 to-transparent" />
        </div>

        <div className="px-4 sm:px-6 -mt-12 relative space-y-5">
          <div className="space-y-2">
            <div className="flex flex-wrap items-center gap-2">
              <OttBadge ott={ott} />
              {detail.year && (
                <span className="font-mono-num tabular-nums text-[12px] text-[#9b9ba8]">
                  {detail.year}
                </span>
              )}
              {scoreBadge && (
                <span
                  aria-label={scoreBadge.ariaLabel}
                  className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded bg-[#e5a93b]/15 border border-[#e5a93b]/30 font-mono-num tabular-nums text-[12px] text-[#f3ca74]"
                >
                  <Star className="h-3 w-3 fill-current" aria-hidden="true" />
                  <span>{scoreBadge.text}</span>
                </span>
              )}
              {detail.rating && (
                <span className="px-1.5 py-0.5 rounded text-[11px] font-mono-num bg-[#17171d] border border-white/[0.08] text-[#d4d4dc]">
                  {detail.rating}
                </span>
              )}
              {detail.runtime && (
                <span className="font-mono-num tabular-nums text-[12px] text-[#9b9ba8]">
                  {detail.runtime}
                </span>
              )}
            </div>

            <h1 className="font-display text-[24px] font-semibold tracking-tight text-[#f4f4f6]">
              {detail.title}
            </h1>
          </div>

          <div className="flex items-center gap-2.5">
            <button
              type="button"
              disabled={isUnreleasedAnime}
              onClick={handlePrimaryPlay}
              className="btn-press flex-1 min-w-0 min-h-[48px] px-5 rounded-xl bg-[#f4f4f6] text-[#08080a] font-semibold text-[15px] inline-flex items-center justify-center gap-2 cursor-pointer disabled:opacity-50 disabled:cursor-not-allowed"
            >
              <Play className="h-4.5 w-4.5 fill-current shrink-0" />
              <span className="truncate">{primaryLabel}</span>
            </button>

            {detail.type === "movie" && downloadsEnabled && (
              movieDownload?.status === "completed" && movieDownload.fileExists ? (
                <span className="min-h-[48px] px-3.5 rounded-xl bg-[#111115] border border-white/[0.08] text-[13px] text-emerald-300 inline-flex items-center gap-2 shrink-0">
                  <HardDrive className="h-4 w-4" />
                  <span className="hidden sm:inline">Downloaded</span>
                </span>
              ) : movieDownload?.status === "downloading" || movieDownload?.status === "queued" ? (
                <button
                  type="button"
                  onClick={() => void onPauseDownload(movieDownload.id)}
                  aria-label="Pause download"
                  className="btn-press min-h-[48px] px-3.5 rounded-xl bg-[#111115] border border-white/[0.1] text-[13px] text-[#f4f4f6] inline-flex items-center gap-1.5 shrink-0 cursor-pointer"
                >
                  <Pause className="h-4 w-4" />
                  <span className="font-mono-num">{Math.round(movieDownload.progress)}%</span>
                </button>
              ) : movieDownload?.status === "paused" ? (
                <button
                  type="button"
                  onClick={() => void onResumeDownload(movieDownload.id)}
                  aria-label="Resume download"
                  className="btn-press min-h-[48px] px-3.5 rounded-xl bg-[#111115] border border-white/[0.1] text-[13px] text-[#f4f4f6] inline-flex items-center gap-1.5 shrink-0 cursor-pointer"
                >
                  <Download className="h-4 w-4" />
                  <span>Resume</span>
                </button>
              ) : (
                <button
                  type="button"
                  onClick={() => queueDownload(detail.id, "", detail.runtime)}
                  aria-label="Download movie"
                  className="btn-press min-h-[48px] min-w-[48px] px-3.5 rounded-xl bg-[#111115] border border-white/[0.1] text-[13.5px] font-medium text-[#f4f4f6] inline-flex items-center justify-center gap-2 shrink-0 cursor-pointer"
                >
                  <Download className="h-4 w-4" />
                  <span className="hidden sm:inline">Download</span>
                </button>
              )
            )}

            <button
              type="button"
              onClick={() => void handleToggleWatchlist()}
              aria-label={inWatchlist ? "Remove from Watchlist" : "Add to Watchlist"}
              aria-pressed={inWatchlist}
              className={`btn-press min-h-[48px] min-w-[48px] rounded-xl border flex items-center justify-center shrink-0 cursor-pointer ${
                inWatchlist
                  ? "bg-[#e5a93b]/15 border-[#e5a93b]/45 text-[#e5a93b]"
                  : "bg-[#111115] border-white/[0.1] text-[#f4f4f6]"
              }`}
            >
              <Bookmark className={`h-5 w-5 ${inWatchlist ? "fill-current" : ""}`} />
            </button>
          </div>

          {detail.desc && (
            <p className="text-[14px] leading-[1.6] text-[#c8c8d2]">{detail.desc}</p>
          )}

          {detail.genres.length > 0 && <GenrePills genres={detail.genres} />}

          {detail.type === "series" && (
            <section className="space-y-3 pt-1">
              <div className="flex flex-wrap items-center justify-between gap-2 border-b border-white/[0.065] pb-3">
                <div className="flex items-baseline gap-2">
                  <h2 className="font-display text-[17px] font-semibold">Episodes</h2>
                  <span className="font-mono-num text-[12px] text-[#838391]">
                    {isAnime && releasedEpisodes > 0 ? releasedEpisodes : episodes.length}
                  </span>
                </div>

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
                  <div className="flex flex-wrap gap-1.5">
                    {detail.seasons.map((s) => {
                      const active = (selectedSeason?.id || selectedSeasonId) === s.id;
                      return (
                        <button
                          key={s.id}
                          type="button"
                          aria-pressed={active}
                          onClick={() => void handleSelectSeason(s.id)}
                          className={`btn-press min-h-[44px] px-3.5 rounded-lg text-[13px] font-medium cursor-pointer ${
                            active
                              ? "bg-[#f4f4f6] text-[#08080a] font-semibold"
                              : "bg-[#111115] border border-white/[0.08] text-[#9b9ba8]"
                          }`}
                        >
                          {s.label}
                        </button>
                      );
                    })}
                  </div>
                ) : null}
              </div>

              {isAnime && (releasedEpisodes > 1 || animeProviderOptions.length > 0) && (
                <div className="space-y-2">
                  <div className="flex flex-wrap items-center justify-between gap-2.5">
                    {releasedEpisodes > 1 && (
                      <form
                        onSubmit={(e) => void handleEpisodeJumpSubmit(e)}
                        noValidate
                        className="flex items-center gap-1.5"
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
                          className={`min-h-[44px] w-[132px] px-3 rounded-xl bg-[#111115] border font-mono-num tabular-nums text-[14px] text-[#f4f4f6] placeholder:text-[#6e6e7c] focus:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60 ${
                            episodeJumpError
                              ? "border-rose-400/60"
                              : "border-white/[0.1] focus:border-white/[0.22]"
                          }`}
                        />
                        <button
                          type="submit"
                          disabled={jumpingEpisode || loadingSeason}
                          aria-label="Jump to episode"
                          className="btn-press min-h-[44px] px-4 rounded-xl bg-[#1a1a22] border border-white/[0.1] text-[13.5px] font-medium text-[#f4f4f6] inline-flex items-center justify-center gap-1.5 cursor-pointer disabled:opacity-50"
                        >
                          {jumpingEpisode && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                          <span>Jump</span>
                        </button>
                      </form>
                    )}

                    {animeProviderOptions.length > 0 && (
                      <div className="flex items-center gap-2 ml-auto">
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
                      onClick={() => void handleLoadEarlierEpisodes()}
                      className="btn-press min-h-[44px] px-3 rounded-lg bg-white/[0.07] text-[#f4f4f6] text-[12.5px] font-medium cursor-pointer disabled:opacity-50"
                    >
                      Earlier
                    </button>
                    <button
                      type="button"
                      disabled={loadingSeason || jumpingEpisode}
                      onClick={() => void handleSelectSeason(selectedSeasonId)}
                      className="btn-press min-h-[44px] px-3 rounded-lg bg-white/[0.05] text-[#c8c8d2] text-[12.5px] font-medium cursor-pointer disabled:opacity-50"
                    >
                      Ep 1
                    </button>
                  </div>
                </div>
              )}

              {loadingSeason && episodes.length === 0 ? (
                <div className="space-y-2.5">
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
                          onClick={() => handlePlayEpisode(ep, idx)}
                          className="flex-1 min-w-0 min-h-[44px] flex items-center gap-3 text-left cursor-pointer rounded-lg focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60"
                        >
                          <div className="relative w-[112px] sm:w-[144px] aspect-video shrink-0 rounded-lg overflow-hidden border border-white/[0.08]">
                            <MediaImage
                              proxyBaseUrl={proxyBaseUrl}
                              src={ep.still || detail.backdrop || detail.poster}
                              alt=""
                              fallbackLabel={`E${epNum}`}
                            />
                            <span className="absolute inset-0 bg-black/25 flex items-center justify-center">
                              <span className="h-8 w-8 rounded-full bg-black/70 text-white flex items-center justify-center">
                                <Play className="h-3.5 w-3.5 fill-current translate-x-[0.5px]" />
                              </span>
                            </span>
                            {pct > 0 && (
                              <div className="absolute bottom-0 inset-x-0 h-[3px] bg-white/20">
                                <div className="h-full bg-[#e5a93b]" style={{ width: `${pct}%` }} />
                              </div>
                            )}
                          </div>

                          <div className="flex-1 min-w-0 space-y-1">
                            <div className="flex items-start gap-1.5">
                              <span className="font-mono-num text-[11.5px] text-[#9b9ba8] shrink-0 mt-0.5">
                                E{String(epNum).padStart(2, "0")}
                              </span>
                              <span className="text-[14px] font-medium text-[#f4f4f6] line-clamp-2 sm:truncate">
                                {ep.title || `Episode ${epNum}`}
                              </span>
                            </div>
                            <div className="flex flex-wrap items-center gap-2 text-[11.5px] text-[#838391]">
                              {ep.runtime && <span className="font-mono-num">{ep.runtime}</span>}
                              {watched && (
                                <span className="inline-flex items-center gap-0.5 text-emerald-300">
                                  <Check className="h-3 w-3" />
                                  Watched
                                </span>
                              )}
                              {isOffline && (
                                <span className="inline-flex items-center gap-0.5 text-[#d4d4dc]">
                                  <HardDrive className="h-3 w-3" />
                                  Offline
                                </span>
                              )}
                            </div>
                          </div>
                        </button>

                        <div className="flex items-center justify-end gap-1.5 sm:gap-1 shrink-0 pt-1 sm:pt-0 border-t border-white/[0.05] sm:border-t-0">
                          <button
                            type="button"
                            onClick={() => void handleToggleWatched(ep, idx)}
                            aria-label={watched ? "Mark as unwatched" : "Mark as watched"}
                            className="btn-press min-h-[44px] min-w-[44px] rounded-lg flex items-center justify-center text-[#838391] cursor-pointer"
                          >
                            {watched ? (
                              <CheckCircle2 className="h-4.5 w-4.5 text-emerald-400" />
                            ) : (
                              <Circle className="h-4.5 w-4.5" />
                            )}
                          </button>

                          {downloadsEnabled && (
                            isOffline ? null : dl?.status === "downloading" || dl?.status === "queued" ? (
                              <button
                                type="button"
                                onClick={() => void onPauseDownload(dl.id)}
                                aria-label="Pause download"
                                className="btn-press min-h-[44px] min-w-[44px] rounded-lg flex items-center justify-center text-[#e5a93b] cursor-pointer"
                              >
                                <span className="font-mono-num text-[11px]">{Math.round(dl.progress)}%</span>
                              </button>
                            ) : dl?.status === "paused" ? (
                              <button
                                type="button"
                                onClick={() => void onResumeDownload(dl.id)}
                                aria-label="Resume download"
                                className="btn-press min-h-[44px] min-w-[44px] rounded-lg flex items-center justify-center text-[#f4f4f6] cursor-pointer"
                              >
                                <Download className="h-4.5 w-4.5" />
                              </button>
                            ) : (
                              <button
                                type="button"
                                onClick={() => queueDownload(ep.id, `S${sNum} E${epNum}`, ep.runtime)}
                                aria-label={`Download S${sNum} E${epNum}`}
                                className="btn-press min-h-[44px] min-w-[44px] rounded-lg flex items-center justify-center text-[#9b9ba8] cursor-pointer"
                              >
                                <Download className="h-4.5 w-4.5" />
                              </button>
                            )
                          )}
                        </div>
                      </div>
                    );
                  })}
                </div>
              )}

              {nextPage && (
                <button
                  type="button"
                  disabled={loadingSeason}
                  onClick={() => void handleLoadMoreEpisodes()}
                  className="btn-press w-full min-h-[44px] rounded-xl bg-[#111115] border border-white/[0.08] text-[13.5px] font-medium text-[#d4d4dc] inline-flex items-center justify-center gap-2 cursor-pointer disabled:opacity-50"
                >
                  {loadingSeason && <Loader2 className="h-4 w-4 animate-spin" />}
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
                    vertical={item.ott === "anime" || isPortraitPosterUrl(item.poster)}
                    onSelect={onOpenTitle}
                  />
                ))}
              </div>
            </section>
          )}
        </div>
      </div>
    </div>
  );
}
