import { useEffect, useMemo, useRef, useState } from "react";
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
  formatTime,
  isWatchProgressCompleted,
  parseRuntimeSeconds,
  pickInitialSeasonId,
  proxyImg,
  resolveWatchProgressMs,
  type ActivePlaybackTarget,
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
import { DetailFacts, GenrePills, MediaImage, OttBadge, PosterCard, Select } from "@mirror/ui";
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
  const seasonReqRef = useRef(0);

  const downloadsEnabled = canStartDownloads(capabilities, false);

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

    api
      .getTitle(ott, titleId)
      .then(async (res) => {
        if (cancelled) return;
        setBundle(res);
        setProgressMap(res.progress);
        setInWatchlist(res.inWatchlist);

        if (res.detail.type === "series") {
          const initSeasonId = pickInitialSeasonId(
            res.detail.seasons,
            res.progress,
            res.detail.seasonId,
          );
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
    () => bundle?.detail.seasons.find((s) => s.id === selectedSeasonId) ?? null,
    [bundle, selectedSeasonId],
  );

  useEffect(() => {
    if (!bundle || bundle.detail.type !== "series") {
      setSeriesCta(null);
      return;
    }
    let cancelled = false;
    api
      .resolveSeriesPrimaryCta({
        ott,
        titleId: bundle.detail.id,
        selectedSeason,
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
  }, [bundle, ott, selectedSeason, episodes, progressMap]);

  const handleSelectSeason = async (seasonId: string) => {
    setSelectedSeasonId(seasonId);
    setEpisodes([]);
    setNextPage(null);
    const reqId = ++seasonReqRef.current;
    setLoadingSeason(true);
    try {
      const page = await api.getSeason(ott, seasonId, 1);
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

  const handleLoadMoreEpisodes = async () => {
    if (!nextPage || !selectedSeasonId || loadingSeason) return;
    const reqId = ++seasonReqRef.current;
    setLoadingSeason(true);
    try {
      const page = await api.getSeason(ott, selectedSeasonId, nextPage);
      if (seasonReqRef.current === reqId) {
        setEpisodes((prev) => [...prev, ...page.items]);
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

  const primaryLabel =
    detail.type === "series"
      ? seriesCta?.label || "Play S1 · E1"
      : movieStartSec > 5
        ? `Resume (${formatTime(movieStartSec)})`
        : "Play";

  const handlePrimaryPlay = () => {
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

        <button
          type="button"
          onClick={() => void handleToggleWatchlist()}
          aria-label={inWatchlist ? "Remove from Watchlist" : "Add to Watchlist"}
          className={`btn-press min-h-[44px] min-w-[44px] rounded-xl flex items-center justify-center cursor-pointer ${
            inWatchlist ? "text-[#e5a93b]" : "text-[#d4d4dc]"
          }`}
        >
          <Bookmark className={`h-5 w-5 ${inWatchlist ? "fill-current" : ""}`} />
        </button>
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
              {detail.year && <span className="font-mono-num text-[12px] text-[#9b9ba8]">{detail.year}</span>}
              {detail.rating && (
                <span className="px-1.5 py-0.5 rounded text-[11px] font-mono-num bg-[#17171d] border border-white/[0.08] text-[#d4d4dc]">
                  {detail.rating}
                </span>
              )}
              {detail.runtime && (
                <span className="font-mono-num text-[12px] text-[#9b9ba8]">{detail.runtime}</span>
              )}
              {detail.imdbRating && (
                <span className="inline-flex items-center gap-1 font-mono-num text-[12px] text-[#e5a93b]">
                  <Star className="h-3.5 w-3.5 fill-current" />
                  {detail.imdbRating}
                </span>
              )}
            </div>

            <h1 className="font-display text-[24px] font-semibold tracking-tight text-[#f4f4f6]">
              {detail.title}
            </h1>
          </div>

          <div className="flex flex-wrap items-center gap-2.5">
            <button
              type="button"
              onClick={handlePrimaryPlay}
              className="btn-press flex-1 min-w-[200px] min-h-[48px] px-5 rounded-xl bg-[#f4f4f6] text-[#08080a] font-semibold text-[15px] inline-flex items-center justify-center gap-2 cursor-pointer"
            >
              <Play className="h-4.5 w-4.5 fill-current" />
              <span className="truncate">{primaryLabel}</span>
            </button>

            {detail.type === "movie" && downloadsEnabled && (
              movieDownload?.status === "completed" && movieDownload.fileExists ? (
                <span className="min-h-[48px] px-4 rounded-xl bg-[#111115] border border-white/[0.08] text-[13px] text-emerald-300 inline-flex items-center gap-2">
                  <HardDrive className="h-4 w-4" />
                  Downloaded
                </span>
              ) : movieDownload?.status === "downloading" || movieDownload?.status === "queued" ? (
                <button
                  type="button"
                  onClick={() => void onPauseDownload(movieDownload.id)}
                  className="btn-press min-h-[48px] px-4 rounded-xl bg-[#111115] border border-white/[0.1] text-[13px] text-[#f4f4f6] inline-flex items-center gap-2 cursor-pointer"
                >
                  <Pause className="h-4 w-4" />
                  <span className="font-mono-num">{Math.round(movieDownload.progress)}%</span>
                </button>
              ) : movieDownload?.status === "paused" ? (
                <button
                  type="button"
                  onClick={() => void onResumeDownload(movieDownload.id)}
                  className="btn-press min-h-[48px] px-4 rounded-xl bg-[#111115] border border-white/[0.1] text-[13px] text-[#f4f4f6] inline-flex items-center gap-2 cursor-pointer"
                >
                  <Download className="h-4 w-4" />
                  <span>Resume</span>
                </button>
              ) : (
                <button
                  type="button"
                  onClick={() => queueDownload(detail.id, "", detail.runtime)}
                  className="btn-press min-h-[48px] px-4 rounded-xl bg-[#111115] border border-white/[0.1] text-[13.5px] font-medium text-[#f4f4f6] inline-flex items-center gap-2 cursor-pointer"
                >
                  <Download className="h-4 w-4" />
                  <span>Download</span>
                </button>
              )
            )}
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
                  <span className="font-mono-num text-[12px] text-[#838391]">{episodes.length}</span>
                </div>

                {detail.seasons.length > 4 ? (
                  <Select
                    ariaLabel="Select season"
                    value={selectedSeasonId}
                    onChange={(id) => void handleSelectSeason(id)}
                    minWidth={156}
                    className="ios-select"
                    options={detail.seasons.map((s) => ({
                      value: s.id,
                      label: s.label,
                      hint: s.episodes > 0 ? `${s.episodes} eps` : undefined,
                    }))}
                  />
                ) : (
                  <div className="flex flex-wrap gap-1.5">
                    {detail.seasons.map((s) => (
                      <button
                        key={s.id}
                        type="button"
                        aria-pressed={s.id === selectedSeasonId}
                        onClick={() => void handleSelectSeason(s.id)}
                        className={`btn-press min-h-[44px] px-3.5 rounded-lg text-[13px] font-medium cursor-pointer ${
                          s.id === selectedSeasonId
                            ? "bg-[#f4f4f6] text-[#08080a] font-semibold"
                            : "bg-[#111115] border border-white/[0.08] text-[#9b9ba8]"
                        }`}
                      >
                        {s.label}
                      </button>
                    ))}
                  </div>
                )}
              </div>

              {loadingSeason && episodes.length === 0 ? (
                <div className="space-y-2.5">
                  {[0, 1, 2].map((i) => (
                    <div key={i} className="h-24 rounded-xl skeleton-shimmer" />
                  ))}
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

                    return (
                      <div
                        key={ep.id}
                        className="p-3 flex flex-col sm:flex-row sm:items-center gap-2.5 sm:gap-3"
                      >
                        <button
                          type="button"
                          onClick={() => handlePlayEpisode(ep, idx)}
                          className="flex-1 min-w-0 min-h-[44px] flex items-center gap-3 text-left cursor-pointer"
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

          {detail.moreDetails.length > 0 && <DetailFacts facts={detail.moreDetails} />}

          {detail.suggest.length > 0 && (
            <section className="space-y-3 pt-1">
              <h2 className="font-display text-[17px] font-semibold">More Like This</h2>
              <div className="flex gap-3 overflow-x-auto no-scrollbar pb-1">
                {detail.suggest.map((item) => (
                  <PosterCard
                    key={`${item.ott}-${item.id}`}
                    item={item}
                    proxyBaseUrl={proxyBaseUrl}
                    vertical={isPortraitPosterUrl(item.poster)}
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
