import { useEffect, useId, useMemo, useRef, useState, type FormEvent } from "react";
import {
  ArrowLeft,
  Bookmark,
  Cast,
  Check,
  CheckCircle2,
  Circle,
  Download,
  ExternalLink,
  HardDrive,
  Loader2,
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
  findSeasonForSelection,
  getAnimeAudioFromIds,
  getAnimeAudioLabel,
  getReleasedEpisodeCount,
  isAnimeOtt,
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
  DetailFacts,
  filterNonImdbDetailFacts,
  GenrePills,
  MediaImage,
  OttBadge,
  resolveTitleScoreBadge,
  Select,
  useTitleImdbRating,
} from "@mirror/ui";
import { isCastStatusActive } from "./CastMiniBar";
import { MoreLikeThisSection } from "./MoreLikeThisSection";

const IS_MAC =
  typeof navigator !== "undefined" &&
  /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent);

interface DownloadItemReq {
  ott: Ott;
  titleId: string;
  contentId: string;
  title: string;
  epLabel: string;
  poster: string;
  durationHintSec: number;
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
  onWatchlistChanged: () => void;
  onProgressChanged: () => void;
  onToast: (msg: string) => void;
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
  const [nextPage, setNextPage] = useState<number | null>(null);
  const [loadingSeason, setLoadingSeason] = useState(false);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [inWatchlist, setInWatchlist] = useState(false);
  const [metaState, setMetaState] = useState<{ key: string; data: EnrichedMetadata } | null>(null);
  const [seriesCta, setSeriesCta] = useState<SeriesPrimaryCta | null>(null);
  const [queueingBulk, setQueueingBulk] = useState<"season" | "show" | null>(null);
  const [loadedMinPage, setLoadedMinPage] = useState(1);
  const [episodeJumpInput, setEpisodeJumpInput] = useState("");
  const [episodeJumpError, setEpisodeJumpError] = useState<string | null>(null);
  const [episodeJumpStatus, setEpisodeJumpStatus] = useState("");
  const [jumpingEpisode, setJumpingEpisode] = useState(false);
  const [highlightedEpisodeNum, setHighlightedEpisodeNum] = useState<number | null>(null);
  const [jumpScrollSeq, setJumpScrollSeq] = useState(0);
  const seasonReqIdRef = useRef(0);
  const jumpInputId = useId();
  const jumpErrorId = useId();
  const jumpInputRef = useRef<HTMLInputElement | null>(null);
  const episodeRowRefs = useRef<Map<number, HTMLDivElement>>(new Map());
  const episodeActionRefs = useRef<Map<number, HTMLButtonElement>>(new Map());
  const preferredAnimeAudio = resolveAnimePreferences(settings).audioEdition;
  const prevPreferredAudioRef = useRef<AnimeAudioEdition>(preferredAnimeAudio);
  const fetchedTitleImdb = useTitleImdbRating(bundle?.detail ?? null, api.getTitleImdbRating);

  useEffect(() => {
    if (prevPreferredAudioRef.current === preferredAnimeAudio) return;
    prevPreferredAudioRef.current = preferredAnimeAudio;
    if (!isAnimeOtt(ott)) return;
    setSelectedSeasonId((curr) =>
      curr ? switchAnimeSeasonAudio(curr, preferredAnimeAudio) ?? curr : curr,
    );
    setEpisodes((prev) => remapAnimeEpisodesAudio(prev, preferredAnimeAudio));
  }, [ott, preferredAnimeAudio]);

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
                  if (audio && res.detail.episodes &&
                      switchAnimeSeasonAudio(res.detail.seasonId, audio) === desiredSeasonId) {
                    setEpisodes(remapAnimeEpisodesAudio(res.detail.episodes.items, audio));
                    setNextPage(res.detail.episodes.nextPage);
                  } else {
                    setError("Couldn’t load episodes for this season. Please retry.");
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
  }, [ott, titleId, settings.tmdbApiKey]);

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
        onToast(`Failed to load season: ${e}`);
      }
    } finally {
      if (seasonReqIdRef.current === reqId) {
        setLoadingSeason(false);
      }
    }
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
        onToast(`Failed to load earlier episodes: ${e}`);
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
      onToast(`Failed to load episodes: ${e}`);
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
            className="btn-press h-8.5 px-3 rounded-lg bg-[#111115]/90 hover:bg-[#1a1a22] border border-white/[0.1] text-[13px] text-[#e4e4ec] inline-flex items-center gap-1.5 cursor-pointer"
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
    return (
      <div className="h-full overflow-y-auto">
        <div
          data-tauri-drag-region={showDragRegion ? true : undefined}
          className="sticky top-0 z-20 h-14 px-6 sm:px-8 flex items-center bg-[#08080a]/92 backdrop-blur-md border-b border-white/[0.065]"
        >
          <button
            type="button"
            onClick={onBack}
            className="btn-press h-8.5 px-3.5 rounded-lg bg-white/[0.06] hover:bg-white/[0.11] text-[13px] text-[#e4e4ec] inline-flex items-center gap-1.5 cursor-pointer"
          >
            <ArrowLeft className="h-4 w-4" />
            <span>Back</span>
          </button>
        </div>
        <div className="px-6 sm:px-8 pt-6">
          <div className="p-4 rounded-xl bg-rose-500/10 border border-rose-500/25 text-[13.5px] text-rose-200">
            {error || "Title could not be loaded."}
          </div>
        </div>
      </div>
    );
  }

  const { detail, trackPref, skipRange } = bundle;
  const isAnime = isAnimeOtt(detail.ott);
  const activeSeason = findSeasonForSelection(detail.seasons, selectedSeasonId);
  const activeAudioEdition: AnimeAudioEdition =
    getAnimeAudioFromIds(undefined, selectedSeasonId) ??
    preferredAnimeAudio;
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
        setEpisodeJumpError(`Couldn't load episode ${validation.episodeNumber}: ${String(err)}`);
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

  const handleDownloadSeason = async () => {
    if (!activeSeason || queueingBulk) return;
    setQueueingBulk("season");
    try {
      const allEps = await fetchAllSeasonEpisodes(activeSeason);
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
        }));
      onEnqueueDownloadBatch(reqs, activeSeason.label);
    } catch (e) {
      onToast(`Failed to prepare season download: ${e}`);
    } finally {
      setQueueingBulk(null);
    }
  };

  const handleDownloadEntireShow = async () => {
    if (detail.seasons.length === 0 || queueingBulk) return;
    setQueueingBulk("show");
    try {
      // Fetch all seasons in parallel for fast bulk queueing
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
      onEnqueueDownloadBatch(reqs, detail.title);
    } catch (e) {
      onToast(`Failed to prepare show download: ${e}`);
    } finally {
      setQueueingBulk(null);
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
        getAnimeAudioFromIds(target.contentId, target.seasonId) ?? activeAudioEdition,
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
      onWatchlistChanged();
    } catch (e) {
      onToast(`Watchlist update failed: ${e}`);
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
    await api.saveProgress(updated).catch(() => {});
    onProgressChanged();
  };

  const currentDetailKey = `${detail.ott}:${detail.id}`;
  const meta = metaState && metaState.key === currentDetailKey ? metaState.data : null;
  const displayGenres = meta?.genres.length ? meta.genres : detail.genres;
  const displayMoreDetails = filterNonImdbDetailFacts(detail.moreDetails);
  const scoreBadge = resolveTitleScoreBadge({
    type: detail.type,
    ott: detail.ott,
    providerImdbRating: detail.imdbRating,
    providerMoreDetails: detail.moreDetails,
    fetchedTitleImdbRating: fetchedTitleImdb,
    tmdbRating: meta?.rating ?? null,
  });

  return (
    <div className="h-full overflow-y-auto pb-20">
      <div
        data-tauri-drag-region={showDragRegion ? true : undefined}
        className="sticky top-0 z-30 h-14 px-6 sm:px-8 flex items-center bg-gradient-to-b from-[#08080a]/88 via-[#08080a]/45 to-transparent"
      >
        <button
          type="button"
          onClick={onBack}
          className="btn-press h-8.5 px-3 rounded-lg bg-[#111115]/90 hover:bg-[#1a1a22] border border-white/[0.1] text-[13px] text-[#e4e4ec] inline-flex items-center gap-1.5 cursor-pointer"
        >
          <ArrowLeft className="h-3.5 w-3.5" />
          <span>Back</span>
        </button>
      </div>

      {/* Full-bleed theatrical backdrop */}
      <div className="hero-spotlight relative -mt-14 pt-14 min-h-[460px] flex flex-col justify-end overflow-hidden">
        {detail.backdrop && (
          <img
            src={proxyImg(proxyBaseUrl, detail.backdrop)}
            alt=""
            decoding="async"
            className="animate-hero-img absolute inset-0 w-full h-full object-cover object-[50%_18%]"
          />
        )}
        <div className="absolute inset-0 bg-gradient-to-r from-[#08080a] via-[#08080a]/80 to-[#08080a]/20" />
        <div className="absolute inset-0 bg-gradient-to-t from-[#08080a] via-[#08080a]/30 to-[#08080a]/45" />

        <div className="relative z-10 px-6 sm:px-8 pb-8 pt-20 grid grid-cols-1 xl:grid-cols-[minmax(0,1fr)_310px] gap-8 items-end">
          <div className="space-y-4 min-w-0">
            <div className="flex flex-wrap items-center gap-2 text-[12px]">
              <OttBadge ott={detail.ott} />
              {detail.year && (
                <span className="font-mono-num tabular-nums text-[#c8c8d2]">{detail.year}</span>
              )}
              {scoreBadge && (
                <span
                  aria-label={scoreBadge.ariaLabel}
                  className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded bg-[#e5a93b]/15 border border-[#e5a93b]/30 text-[#f3ca74] font-mono-num tabular-nums"
                >
                  <Star className="h-3 w-3 fill-current" aria-hidden="true" />
                  <span>{scoreBadge.text}</span>
                </span>
              )}
              {detail.rating && (
                <span className="px-1.5 py-0.5 rounded bg-white/[0.08] font-mono-num text-[11px] text-[#e4e4ec]">
                  {detail.rating}
                </span>
              )}
              {detail.runtime && (
                <span className="font-mono-num tabular-nums text-[#9b9ba8]">{detail.runtime}</span>
              )}
              {detail.quality && (
                <span className="px-1.5 py-0.5 rounded border border-white/[0.15] font-mono-num tabular-nums text-[10.5px] text-[#c8c8d2]">
                  {detail.quality}
                </span>
              )}
            </div>

            <h1 className="font-display text-[38px] leading-[1.06] font-semibold text-[#f4f4f6]">
              {detail.title}
            </h1>

            {meta?.tagline && (
              <p className="text-[13.5px] italic text-[#9b9ba8]">{meta.tagline}</p>
            )}

            {detail.desc && (
              <p className="text-[14px] leading-[1.6] text-[#c8c8d2] max-w-[66ch]">
                {detail.desc}
              </p>
            )}

            <GenrePills genres={displayGenres} />

            <div className="flex flex-wrap items-center gap-2.5 pt-2">
              <button
                type="button"
                disabled={isUnreleasedAnime}
                onClick={() => onPlay(target, false)}
                className="btn-press h-10 px-5 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] font-semibold text-[13.5px] inline-flex items-center gap-2 cursor-pointer disabled:opacity-45 disabled:cursor-not-allowed"
              >
                <Play className="h-3.5 w-3.5 fill-current translate-x-[1px]" />
                <span>{primaryCtaLabel}</span>
                {primaryOffline && (
                  <span className="ml-0.5 px-1.5 py-0.5 rounded bg-black/10 text-[10.5px] font-mono-num">
                    Offline
                  </span>
                )}
              </button>

              <button
                type="button"
                onClick={handleToggleWatchlist}
                className={`btn-press h-10 px-4 rounded-lg border text-[13px] font-medium inline-flex items-center gap-2 cursor-pointer ${
                  inWatchlist
                    ? "bg-white/[0.12] border-white/[0.2] text-[#f4f4f6]"
                    : "bg-[#121217]/90 hover:bg-[#1a1a22] border-white/[0.1] text-[#d4d4dc]"
                }`}
              >
                {inWatchlist ? (
                  <Check className="h-3.5 w-3.5" />
                ) : (
                  <Bookmark className="h-3.5 w-3.5" />
                )}
                <span>{inWatchlist ? "In Watchlist" : "Watchlist"}</span>
              </button>

              {ffmpegAvailable &&
                !isAnime &&
                (() => {
                  // Movie: show live inline download progress + Pause/Resume/Cancel
                  if (detail.type === "movie") {
                    const activeDl = activeDownloadByContent.get(detail.id);
                    if (activeDl) {
                      const isPaused = activeDl.status === "paused";
                      const pct = Math.round(activeDl.progress);
                      return (
                        <div className="relative h-10 rounded-lg bg-[#121217]/95 border border-white/[0.12] overflow-hidden inline-flex items-center">
                          <div
                            className="absolute inset-y-0 left-0 bg-[#e5a93c]/20 pointer-events-none transition-[width] duration-200"
                            style={{ width: `${Math.max(4, pct)}%` }}
                          />
                          <div className="relative flex items-center gap-2 pl-3.5 pr-1.5">
                            <span className="font-mono-num tabular-nums text-[12.5px] font-medium text-[#f4f4f6]">
                              {isPaused
                                ? `Paused · ${pct}%`
                                : activeDl.status === "queued"
                                  ? "Queued…"
                                  : pct >= 96
                                    ? "Remuxing…"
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
                              className="btn-press h-7 w-7 rounded-md bg-white/[0.08] hover:bg-white/[0.16] text-[#f4f4f6] flex items-center justify-center cursor-pointer"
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
                              onClick={() => onCancelDownload(activeDl.id)}
                              className="btn-press h-7 w-7 rounded-md bg-white/[0.06] hover:bg-rose-500/25 text-[#9b9ba8] hover:text-rose-200 flex items-center justify-center cursor-pointer"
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
                          onEnqueueDownload({
                            ott: detail.ott,
                            titleId: detail.id,
                            contentId: target.contentId,
                            title: detail.title,
                            epLabel: "",
                            poster: detail.poster,
                            durationHintSec: parseRuntimeSeconds(detail.runtime),
                          })
                        }
                        className="btn-press h-10 px-4 rounded-lg bg-[#121217]/90 hover:bg-[#1a1a22] border border-white/[0.1] text-[13px] font-medium text-[#d4d4dc] inline-flex items-center gap-2 cursor-pointer"
                      >
                        <Download className="h-3.5 w-3.5" />
                        <span>Download</span>
                      </button>
                    );
                  }

                  // Series: show live aggregate download pill when episodes are active, plus Download Show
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

                  return (
                    <>
                      {hasActiveShow ? (
                        <div className="relative h-10 rounded-lg bg-[#121217]/95 border border-white/[0.12] overflow-hidden inline-flex items-center">
                          <div
                            className="absolute inset-y-0 left-0 bg-[#e5a93c]/20 pointer-events-none transition-[width] duration-200"
                            style={{ width: `${Math.max(4, avgPct)}%` }}
                          />
                          <div className="relative flex items-center gap-2 pl-3.5 pr-1.5">
                            <span className="font-mono-num tabular-nums text-[12.5px] font-medium text-[#f4f4f6]">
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
                              className="btn-press h-7 w-7 rounded-md bg-white/[0.08] hover:bg-white/[0.16] text-[#f4f4f6] flex items-center justify-center cursor-pointer"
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
                              onClick={() =>
                                showActiveDownloads.forEach((d) => onCancelDownload(d.id))
                              }
                              className="btn-press h-7 w-7 rounded-md bg-white/[0.06] hover:bg-rose-500/25 text-[#9b9ba8] hover:text-rose-200 flex items-center justify-center cursor-pointer"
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
                          className="btn-press h-10 px-4 rounded-lg bg-[#121217]/90 hover:bg-[#1a1a22] border border-white/[0.1] text-[13px] font-medium text-[#d4d4dc] inline-flex items-center gap-2 cursor-pointer disabled:opacity-50"
                        >
                          {queueingBulk === "show" ? (
                            <Loader2 className="h-3.5 w-3.5 animate-spin" />
                          ) : (
                            <Download className="h-3.5 w-3.5" />
                          )}
                          <span>
                            {queueingBulk === "show"
                              ? "Preparing…"
                              : detail.seasons.length > 1
                                ? `Download show (${detail.seasons.length}S)`
                                : "Download show"}
                          </span>
                        </button>
                      )}
                    </>
                  );
                })()}

              {(() => {
                const isPlayingThisOnTv =
                  Boolean(activeTv && tvReachable) &&
                  isCastStatusActive(activeCastStatus.state) &&
                  activeCastStatus.ott === detail.ott &&
                  (activeCastStatus.contentId === target.contentId ||
                    activeCastStatus.titleId === detail.id);
                const isCastingThis = castingContentId === target.contentId;
                return (
                  <button
                    type="button"
                    disabled={isCastingThis}
                    onClick={() =>
                      isPlayingThisOnTv ? onOpenTvRemote() : onCastToTv(target)
                    }
                    title={
                      isPlayingThisOnTv && activeTv
                        ? `Playing on ${activeTv.name} — open TV Remote`
                        : activeTv
                          ? `Cast to ${activeTv.name}`
                          : "Cast to Mirror TV on your LAN"
                    }
                    className={`btn-press h-10 px-4 rounded-lg border text-[13px] font-medium inline-flex items-center gap-2 cursor-pointer disabled:opacity-65 ${
                      isPlayingThisOnTv
                        ? "bg-[#e5a93b]/18 hover:bg-[#e5a93b]/25 border-[#e5a93b]/45 text-[#f4f4f6]"
                        : activeTv && tvReachable
                          ? "bg-[#e5a93b]/14 hover:bg-[#e5a93b]/22 border-[#e5a93b]/40 text-[#f4f4f6]"
                          : "bg-[#121217]/90 hover:bg-[#1a1a22] border-white/[0.1] text-[#d4d4dc]"
                    }`}
                  >
                    {isCastingThis ? (
                      <Loader2 className="h-3.5 w-3.5 animate-spin text-[#e5a93b]" />
                    ) : (
                      <Cast
                        className={`h-3.5 w-3.5 ${
                          activeTv && tvReachable ? "text-[#e5a93b]" : ""
                        }`}
                      />
                    )}
                    <span className="max-w-[190px] truncate">
                      {isCastingThis
                        ? "Sending to TV…"
                        : isPlayingThisOnTv && activeTv
                          ? `Playing on ${activeTv.name} · Remote`
                          : activeTv
                            ? `Play on ${activeTv.name}`
                            : "Cast to TV"}
                    </span>
                  </button>
                );
              })()}

              {mpvAvailable && (
                <button
                  type="button"
                  onClick={() => onPlay(target, true)}
                  className="btn-press h-10 px-4 rounded-lg bg-[#121217]/90 hover:bg-[#1a1a22] border border-white/[0.1] text-[13px] font-medium text-[#d4d4dc] inline-flex items-center gap-2 cursor-pointer"
                >
                  <Tv className="h-3.5 w-3.5" />
                  <span>Open in mpv</span>
                </button>
              )}

              {meta?.trailerKey && (
                <a
                  href={`https://www.youtube.com/watch?v=${meta.trailerKey}`}
                  target="_blank"
                  rel="noreferrer"
                  onClick={(e) => {
                    e.preventDefault();
                    const url = `https://www.youtube.com/watch?v=${meta.trailerKey}`;
                    api
                      .openExternalUrl(url)
                      .catch((err) => onToast(`Could not open link: ${String(err)}`));
                  }}
                  className="btn-press h-10 px-4 rounded-lg bg-[#121217]/90 hover:bg-[#1a1a22] border border-white/[0.1] text-[13px] font-medium text-[#d4d4dc] inline-flex items-center gap-2"
                >
                  <ExternalLink className="h-3.5 w-3.5" />
                  <span>Trailer</span>
                </a>
              )}
            </div>
          </div>

          {(displayMoreDetails.length > 0 || detail.langs.length > 0) && (
            <DetailFacts
              className="rounded-xl bg-[#0e0e13]/92 border border-white/[0.08] p-4 !space-y-2.5"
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

      {/* Body sections */}
      <div className="px-6 sm:px-8 pt-4 space-y-10">
        {detail.type === "series" && (
          <section className="space-y-4">
            <div className="space-y-2 border-b border-white/[0.065] pb-3">
              <div className="flex flex-wrap items-center justify-between gap-4">
                <div className="flex items-baseline gap-2.5">
                  <h2 className="font-display text-[18px] font-semibold text-[#f4f4f6]">
                    Episodes
                  </h2>
                  <span className="font-mono-num tabular-nums text-[12px] text-[#858593]">
                    {isAnime && releasedEpisodes > 0 ? releasedEpisodes : episodes.length}
                  </span>
                </div>

                <div className="flex flex-wrap items-center gap-2.5">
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
                        className={`h-8 w-[124px] px-2.5 rounded-lg bg-[#111115] border font-mono-num tabular-nums text-[12px] text-[#f4f4f6] placeholder:text-[#6e6e7c] focus:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60 ${
                          episodeJumpError
                            ? "border-rose-400/60"
                            : "border-white/[0.09] focus:border-white/[0.2]"
                        }`}
                      />
                      <button
                        type="submit"
                        disabled={jumpingEpisode || loadingSeason}
                        aria-label="Jump to episode"
                        className="btn-press h-8 px-3 rounded-lg bg-[#18181f] hover:bg-[#22222c] border border-white/[0.1] text-[12px] font-medium text-[#f4f4f6] inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
                      >
                        {jumpingEpisode && <Loader2 className="h-3 w-3 animate-spin" />}
                        <span>Jump</span>
                      </button>
                    </form>
                  )}

                  {ffmpegAvailable && !isAnime && detail.seasons.length > 1 && activeSeason && (
                    <button
                      type="button"
                      disabled={queueingBulk !== null}
                      onClick={handleDownloadSeason}
                      className="btn-press h-8 px-3 rounded-lg bg-[#111115] hover:bg-[#1a1a22] border border-white/[0.08] text-[12px] font-medium text-[#d4d4dc] inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
                    >
                      {queueingBulk === "season" ? (
                        <Loader2 className="h-3.5 w-3.5 animate-spin" />
                      ) : (
                        <Download className="h-3.5 w-3.5" />
                      )}
                      <span>
                        {queueingBulk === "season"
                          ? "Queueing…"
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
                            className={`btn-press h-7.5 px-3 rounded-md text-[12.5px] font-medium cursor-pointer ${
                              active
                                ? "bg-[#f4f4f6] text-[#08080a]"
                                : "bg-[#111115] border border-white/[0.07] text-[#9b9ba8] hover:text-[#f4f4f6]"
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
              <div className="flex flex-wrap items-center justify-between gap-2 px-3.5 py-2 rounded-lg bg-[#111115] border border-white/[0.07] text-[12px] text-[#9b9ba8]">
                <span className="font-mono-num tabular-nums">
                  Showing episodes {episodes[0].num}–{episodes[episodes.length - 1].num}
                  {releasedEpisodes > 0 ? ` of ${releasedEpisodes}` : ""}
                </span>
                <div className="flex items-center gap-2">
                  <button
                    type="button"
                    disabled={loadingSeason || jumpingEpisode}
                    onClick={() => void handleLoadEarlierEpisodes()}
                    className="btn-press h-7 px-2.5 rounded-md bg-white/[0.07] hover:bg-white/[0.12] text-[#e4e4ec] font-medium cursor-pointer disabled:opacity-50"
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
              <div className="space-y-2.5">
                {[0, 1, 2, 3].map((i) => (
                  <div key={i} className="h-24 rounded-xl bg-[#111115]" />
                ))}
              </div>
            ) : episodes.length === 0 ? (
              <div className="rounded-xl bg-[#111115] border border-white/[0.07] px-5 py-10 text-center space-y-1.5">
                <p className="text-[14px] font-medium text-[#e4e4ec]">
                  {isUnreleasedAnime
                    ? "Not yet aired"
                    : "No episodes available"}
                </p>
                <p className="text-[12.5px] text-[#8a8a98]">
                  {isUnreleasedAnime
                    ? "Episodes will appear here once this release starts airing."
                    : isAnime
                      ? "No released episodes were returned for this release yet."
                      : "No episodes were returned for this season."}
                </p>
              </div>
            ) : (
              <div className="divide-y divide-white/[0.06] rounded-xl bg-[#111115] border border-white/[0.07] overflow-hidden">
                {episodes.map((ep, idx) => {
                  const epNum = ep.num || idx + 1;
                  const epProg = progressMap[ep.id];
                  const pct =
                    epProg && epProg.durationSec > 0
                      ? Math.min(100, (epProg.positionSec / epProg.durationSec) * 100)
                      : 0;
                  const epTarget = buildEpisodeTarget(idx);
                  const isHighlighted = highlightedEpisodeNum === epNum;
                  return (
                    <div
                      key={ep.id}
                      ref={(el) => {
                        if (el) episodeRowRefs.current.set(epNum, el);
                        else episodeRowRefs.current.delete(epNum);
                      }}
                      data-episode-num={epNum}
                      className={`card-tile flex flex-wrap sm:flex-nowrap items-center gap-3 sm:gap-4 p-3.5 transition-colors ${
                        isHighlighted
                          ? "bg-[#e5a93b]/[0.09] ring-1 ring-inset ring-[#e5a93b]/45"
                          : "hover:bg-white/[0.025]"
                      }`}
                    >
                      <button
                        type="button"
                        onClick={() => onPlay(epTarget, false)}
                        aria-label={`Play ${epTarget.epLabel}${ep.title ? ` ${ep.title}` : ""}`}
                        className="relative w-32 sm:w-[176px] aspect-video shrink-0 rounded-lg overflow-hidden border border-white/[0.08] cursor-pointer"
                      >
                        <MediaImage
                          proxyBaseUrl={proxyBaseUrl}
                          src={ep.still || detail.backdrop}
                          alt={ep.title}
                          fallbackLabel={`E${epNum}`}
                        />
                        <div className="card-overlay absolute inset-0 bg-black/40 flex items-center justify-center">
                          <span className="card-overlay-pill h-9 w-9 rounded-full bg-[#f4f4f6] text-[#08080a] flex items-center justify-center">
                            <Play className="h-3.5 w-3.5 fill-current translate-x-[1px]" />
                          </span>
                        </div>
                        {pct > 0 && (
                          <div className="absolute bottom-0 inset-x-0 h-[2.5px] bg-white/20">
                            <div
                              className="h-full bg-[#e5a93b]"
                              style={{ width: `${pct}%` }}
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
                        className="flex-1 min-w-0 text-left space-y-1 cursor-pointer rounded-md focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60"
                      >
                        <div className="flex items-center gap-2 min-w-0">
                          <span className="font-mono-num tabular-nums text-[11.5px] text-[#9b9ba8] shrink-0">
                            E{String(epNum).padStart(2, "0")}
                          </span>
                          <span className="text-[14px] font-medium text-[#f4f4f6] truncate">
                            {ep.title || `Episode ${epNum}`}
                          </span>
                          {epProg?.completed && (
                            <span className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded text-[10.5px] bg-emerald-500/15 text-emerald-300 shrink-0">
                              <Check className="h-3 w-3" />
                              Watched
                            </span>
                          )}
                          {epTarget.offlineDownloadId && (
                            <span className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded text-[10.5px] bg-white/[0.08] text-[#d4d4dc] shrink-0">
                              <HardDrive className="h-2.5 w-2.5" />
                              Downloaded
                            </span>
                          )}
                        </div>
                        {ep.desc && (
                          <p className="text-[12.5px] leading-relaxed text-[#8a8a98] line-clamp-2 max-w-[72ch]">
                            {ep.desc}
                          </p>
                        )}
                      </button>

                      <div className="flex items-center gap-1.5 shrink-0 sm:ml-auto">
                        {ep.runtime && (
                          <span className="font-mono-num tabular-nums text-[11.5px] text-[#858593] mr-2">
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
                          className="btn-press h-8 w-8 rounded-lg hover:bg-white/[0.08] text-[#858593] hover:text-emerald-300 flex items-center justify-center cursor-pointer"
                        >
                          {epProg?.completed ? (
                            <CheckCircle2 className="h-4 w-4 text-emerald-400" />
                          ) : (
                            <Circle className="h-4 w-4" />
                          )}
                        </button>
                        {ffmpegAvailable &&
                          !isAnime &&
                          !epTarget.offlineDownloadId &&
                          (() => {
                            const epDl = activeDownloadByContent.get(ep.id);
                            if (epDl) {
                              const isPaused = epDl.status === "paused";
                              const epPct = Math.round(epDl.progress);
                              return (
                                <div className="relative h-8 rounded-lg bg-[#0d0d12] border border-white/[0.1] overflow-hidden inline-flex items-center">
                                  <div
                                    className="absolute inset-y-0 left-0 bg-[#e5a93c]/20 pointer-events-none transition-[width] duration-200"
                                    style={{ width: `${Math.max(4, epPct)}%` }}
                                  />
                                  <div className="relative flex items-center gap-1 pl-2.5 pr-1">
                                    <span className="font-mono-num tabular-nums text-[11px] text-[#e4e4ec] min-w-[44px]">
                                      {isPaused
                                        ? `Paused`
                                        : epDl.status === "queued"
                                          ? "Queued"
                                          : epPct >= 96
                                            ? "Mux…"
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
                                      className="btn-press h-6 w-6 rounded hover:bg-white/[0.12] text-[#e4e4ec] flex items-center justify-center cursor-pointer"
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
                                      onClick={() => onCancelDownload(epDl.id)}
                                      className="btn-press h-6 w-6 rounded hover:bg-rose-500/25 text-[#8a8a98] hover:text-rose-200 flex items-center justify-center cursor-pointer"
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
                                  onEnqueueDownload({
                                    ott: detail.ott,
                                    titleId: detail.id,
                                    contentId: ep.id,
                                    title: detail.title,
                                    epLabel: epTarget.epLabel,
                                    poster: ep.still || detail.poster,
                                    durationHintSec: parseRuntimeSeconds(ep.runtime),
                                  })
                                }
                                className="btn-press h-8 w-8 rounded-lg hover:bg-white/[0.08] text-[#8a8a98] hover:text-[#f4f4f6] flex items-center justify-center cursor-pointer"
                              >
                                <Download className="h-3.5 w-3.5" />
                              </button>
                            );
                          })()}
                        {(() => {
                          const epPlayingOnTv =
                            Boolean(activeTv && tvReachable) &&
                            isCastStatusActive(activeCastStatus.state) &&
                            activeCastStatus.contentId === ep.id;
                          const epCasting = castingContentId === ep.id;
                          const castTitle =
                            epPlayingOnTv && activeTv
                              ? `Playing on ${activeTv.name} — open TV Remote`
                              : activeTv
                                ? `Cast episode to ${activeTv.name}`
                                : "Cast episode to Mirror TV";
                          return (
                            <button
                              type="button"
                              disabled={epCasting}
                              title={castTitle}
                              aria-label={castTitle}
                              onClick={() =>
                                epPlayingOnTv ? onOpenTvRemote() : onCastToTv(epTarget)
                              }
                              className={`btn-press h-8 w-8 rounded-lg flex items-center justify-center cursor-pointer disabled:opacity-60 ${
                                epPlayingOnTv
                                  ? "bg-[#e5a93b]/18 border border-[#e5a93b]/40 text-[#e5a93b]"
                                  : activeTv && tvReachable
                                    ? "hover:bg-white/[0.08] text-[#e5a93b] hover:text-[#f3ca74]"
                                    : "hover:bg-white/[0.08] text-[#8a8a98] hover:text-[#f4f4f6]"
                              }`}
                            >
                              {epCasting ? (
                                <Loader2 className="h-3.5 w-3.5 animate-spin" />
                              ) : (
                                <Cast className="h-3.5 w-3.5" />
                              )}
                            </button>
                          );
                        })()}
                        {mpvAvailable && (
                          <button
                            type="button"
                            title="Open episode in mpv"
                            aria-label={`Open ${epTarget.epLabel} in mpv`}
                            onClick={() => onPlay(epTarget, true)}
                            className="btn-press h-8 w-8 rounded-lg hover:bg-white/[0.08] text-[#8a8a98] hover:text-[#f4f4f6] flex items-center justify-center cursor-pointer"
                          >
                            <Tv className="h-3.5 w-3.5" />
                          </button>
                        )}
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
                  className="btn-press h-9 px-4 rounded-lg bg-[#111115] hover:bg-[#18181f] border border-white/[0.08] text-[13px] font-medium text-[#e4e4ec] cursor-pointer disabled:opacity-50"
                >
                  {loadingSeason ? "Loading…" : "Load more episodes"}
                </button>
              </div>
            )}
          </section>
        )}

        {meta && meta.cast.length > 0 && (
          <section className="space-y-3">
            <h2 className="font-display text-[17px] font-semibold text-[#f4f4f6]">
              Cast
            </h2>
            <div className="flex gap-3.5 overflow-x-auto no-scrollbar pb-1">
              {meta.cast.map((c) => (
                <div key={c.name} className="w-[124px] shrink-0 space-y-1.5">
                  <div className="w-[124px] h-[154px] rounded-xl overflow-hidden bg-[#111115] border border-white/[0.07]">
                    {c.profile ? (
                      <MediaImage
                        proxyBaseUrl={proxyBaseUrl}
                        src={c.profile}
                        alt={c.name}
                      />
                    ) : (
                      <div className="w-full h-full flex items-center justify-center text-[20px] font-display text-[#858593]">
                        {c.name.slice(0, 1)}
                      </div>
                    )}
                  </div>
                  <p className="text-[12.5px] font-medium text-[#e4e4ec] truncate">
                    {c.name}
                  </p>
                  {c.character && (
                    <p className="text-[11px] text-[#858593] truncate">
                      {c.character}
                    </p>
                  )}
                </div>
              ))}
            </div>
          </section>
        )}

        <MoreLikeThisSection
          detail={detail}
          proxyBaseUrl={proxyBaseUrl}
          smartEnabled={settings.smartRecommendations}
          defaultPersonalize={settings.personalizeRecommendations}
          onOpenTitle={onOpenTitle}
          onToast={onToast}
        />
      </div>
    </div>
  );
}
