import { memo, useEffect, useMemo, useRef, useState } from "react";
import {
  Cast,
  ChevronLeft,
  ChevronRight,
  Download,
  HardDrive,
  Info,
  Play,
  RefreshCw,
  Search,
  Star,
  WifiOff,
  X,
} from "lucide-react";
import {
  formatUpNextEpLabel,
  getAnimeAudioFromIds,
  getAnimeAudioLabel,
  hasUpNextEpisode,
  isAnimeOtt,
  isWatchProgressCompleted,
} from "@mirror/client";
import { HeroSpotlight, MediaImage, MediaRow, MovieDiscoverySection } from "@mirror/ui";
import { api, formatBytes, formatTime } from "../api";
import type {
  ActivePlaybackTarget,
  DiscoverShelf,
  DownloadRecord,
  Home,
  Ott,
  RecommendedTitle,
  SavedTvDevice,
  WatchProgress,
} from "../types";

interface DiscoverViewProps {
  ott: Ott;
  onChangeOtt: (ott: Ott) => void;
  proxyBaseUrl: string;
  smartRecommendations: boolean;
  personalizeRecommendations: boolean;
  continueWatching: WatchProgress[];
  downloads: DownloadRecord[];
  isOffline: boolean;
  checkingOnline: boolean;
  isMac?: boolean;
  isWindowFullscreen?: boolean;
  activeTv: SavedTvDevice | null;
  tvReachable: boolean;
  onMarkOffline: () => void;
  onRetryOnline: () => void;
  onOpenDownloads: () => void;
  onOpenSearch: () => void;
  onDiscoveryPreviewChange?: (open: boolean) => void;
  onPlayOffline: (target: ActivePlaybackTarget) => void;
  onOpenTitle: (ott: Ott, id: string) => void;
  onPlayNow: (ott: Ott, id: string) => Promise<void>;
  onResumeProgress: (item: WatchProgress) => void;
  onCastProgress: (item: WatchProgress) => void;
  onRemoveContinue: (ott: Ott, titleId: string) => void;
}

const IS_MAC =
  typeof navigator !== "undefined" &&
  /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent);

const prefetchTitle = (o: Ott, id: string) => api.prefetchTitle(o, id);

const OTT_TABS: { id: Ott; label: string }[] = [
  { id: "nf", label: "Netflix" },
  { id: "pv", label: "Prime Video" },
  { id: "hs", label: "Hotstar" },
  { id: "anime", label: "Anime" },
];

export function DiscoverView({
  ott,
  onChangeOtt,
  proxyBaseUrl,
  smartRecommendations,
  personalizeRecommendations,
  continueWatching,
  downloads,
  isOffline,
  checkingOnline,
  isMac = IS_MAC,
  isWindowFullscreen = false,
  activeTv,
  tvReachable,
  onMarkOffline,
  onRetryOnline,
  onOpenDownloads,
  onOpenSearch,
  onDiscoveryPreviewChange,
  onPlayOffline,
  onOpenTitle,
  onPlayNow,
  onResumeProgress,
  onCastProgress,
  onRemoveContinue,
}: DiscoverViewProps) {
  const [home, setHome] = useState<Home | null>(null);
  const [shelves, setShelves] = useState<DiscoverShelf[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [scrolled, setScrolled] = useState(false);
  const homeReqIdRef = useRef(0);

  const loadHome = async (targetOtt: Ott, force = false) => {
    const reqId = ++homeReqIdRef.current;
    setLoading(true);
    setError(null);
    try {
      const data = await api.getHome(targetOtt, force);
      if (homeReqIdRef.current !== reqId) return;
      setHome(data);
    } catch (e) {
      if (homeReqIdRef.current !== reqId) return;
      const msg = String(e);
      setError(msg);
      const lower = msg.toLowerCase();
      if (
        lower.includes("network") ||
        lower.includes("dns") ||
        lower.includes("connect") ||
        lower.includes("timed out")
      ) {
        onMarkOffline();
      }
    } finally {
      if (homeReqIdRef.current === reqId) {
        setLoading(false);
      }
    }
  };

  useEffect(() => {
    if (!isOffline) {
      loadHome(ott, false);
    } else {
      setLoading(false);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [ott, isOffline]);

  useEffect(() => {
    let active = true;
    if (isOffline || !smartRecommendations || !personalizeRecommendations) {
      setShelves([]);
      return;
    }
    api
      .getDiscoverShelves()
      .then((res) => {
        if (active) setShelves(res);
      })
      .catch(() => {});
    return () => {
      active = false;
    };
  }, [isOffline, smartRecommendations, personalizeRecommendations]);

  const handleDismissShelfItem = (shelfId: string, item: RecommendedTitle) => {
    setShelves((prev) =>
      prev
        .map((s) =>
          s.id === shelfId
            ? {
                ...s,
                items: s.items.filter(
                  (x) => !(x.ott === item.ott && x.id === item.id),
                ),
              }
            : s,
        )
        .filter((s) => s.items.length > 0),
    );
    api
      .dismissRecommendation(
        item.imdbId,
        item.title,
        item.ott,
        item.id,
        item.topAspect,
      )
      .catch(() => {});
  };

  const playableDownloads = useMemo(
    () => downloads.filter((d) => d.status === "completed" && d.fileExists),
    [downloads],
  );
  const offlineKeys = useMemo(
    () => new Set(playableDownloads.map((d) => `${d.ott}:${d.contentId}`)),
    [playableDownloads],
  );
  const progressByKey = useMemo(
    () => new Map(continueWatching.map((p) => [`${p.ott}:${p.contentId}`, p])),
    [continueWatching],
  );

  return (
    <div
      className="h-full overflow-y-auto pb-20"
      onScroll={(e) => {
        const next = e.currentTarget.scrollTop > 28;
        setScrolled((prev) => (prev === next ? prev : next));
      }}
    >
      {/* Minimal sticky OTT switcher & search bar — zero backdrop-blur for 60fps WebKitGTK */}
      <header
        data-tauri-drag-region={isMac && !isWindowFullscreen ? true : undefined}
        className={`sticky top-0 z-30 px-5 sm:px-8 h-16 flex items-center justify-between gap-3 sm:gap-4 transition-colors duration-150 ${
          scrolled
            ? "surface-bar border-b border-white/[0.065]"
            : "bg-gradient-to-b from-[#08080a]/85 via-[#08080a]/30 to-transparent border-b border-transparent"
        }`}
      >
        <div className="inline-flex items-center p-1 rounded-lg bg-[#111115]/95 border border-white/[0.07] shrink-0">
          {OTT_TABS.map((tab) => {
            const active = tab.id === ott;
            return (
              <button
                key={tab.id}
                type="button"
                onClick={() => onChangeOtt(tab.id)}
                className={`btn-press h-7.5 px-2.5 sm:px-3.5 rounded-md text-[12.5px] sm:text-[13px] font-medium cursor-pointer ${
                  active
                    ? "bg-[#f4f4f6] text-[#08080a]"
                    : "text-[#8e8e9c] hover:text-[#f4f4f6]"
                }`}
              >
                {tab.label}
              </button>
            );
          })}
        </div>

        <button
          type="button"
          onClick={onOpenSearch}
          title={isMac ? "Search titles (⌘K)" : "Search titles (Ctrl+K)"}
          aria-label="Search movies and shows"
          className="input-shell btn-press group h-9 min-w-0 flex-1 max-w-[272px] sm:flex-none sm:w-68 px-2.5 sm:px-3 rounded-lg flex items-center gap-2 sm:gap-2.5 text-left cursor-pointer"
        >
          <Search className="h-3.5 w-3.5 text-[#858593] group-hover:text-[#d4d4dc] transition-colors duration-150 shrink-0" />
          <span className="flex-1 min-w-0 text-[12.5px] text-[#858593] group-hover:text-[#c8c8d2] transition-colors duration-150 truncate">
            Search movies & shows…
          </span>
          <kbd className="hidden sm:inline-block px-1.5 py-0.5 rounded bg-white/[0.05] border border-white/[0.08] font-mono-num text-[10px] text-[#858593] shrink-0">
            {isMac ? "⌘K" : "Ctrl K"}
          </kbd>
        </button>
      </header>

      {/* Full-bleed Hero Spotlight (isolated state so 9s timer never re-renders rails) */}
      <div className="-mt-16">
        {loading && !home ? (
          <div className="h-[480px] w-full skeleton-shimmer" />
        ) : home && home.slider.length > 0 ? (
          <HeroSpotlight
            slides={home.slider}
            proxyBaseUrl={proxyBaseUrl}
            onOpenTitle={onOpenTitle}
            onPlayNow={onPlayNow}
          />
        ) : (
          <div className="h-16" />
        )}
      </div>

      {/* Main Content Rails */}
      <div className="px-8 pt-3 space-y-10">
        {isOffline ? (
          <section className="p-6 rounded-xl bg-[#111115] border border-white/[0.08] flex flex-wrap items-center justify-between gap-5">
            <div className="flex items-center gap-3.5 min-w-0">
              <div className="h-10 w-10 rounded-xl bg-amber-500/12 border border-amber-500/25 flex items-center justify-center shrink-0">
                <WifiOff className="h-4.5 w-4.5 text-amber-300" />
              </div>
              <div className="min-w-0">
                <h2 className="font-display text-[17px] font-semibold text-[#f4f4f6]">
                  You're offline
                </h2>
                <p className="text-[13px] text-[#8a8a98]">
                  {playableDownloads.length > 0
                    ? `${playableDownloads.length} downloaded ${playableDownloads.length === 1 ? "video is" : "videos are"} ready to play locally.`
                    : "Connect to the internet to browse and download titles."}
                </p>
              </div>
            </div>
            <div className="flex items-center gap-2.5">
              <button
                type="button"
                onClick={onOpenDownloads}
                className="btn-press h-9 px-4 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[13px] font-semibold inline-flex items-center gap-1.5 cursor-pointer"
              >
                <Download className="h-3.5 w-3.5" />
                <span>Open Downloads</span>
              </button>
              <button
                type="button"
                disabled={checkingOnline}
                onClick={() => {
                  onRetryOnline();
                  loadHome(ott, true);
                }}
                className="btn-press h-9 px-3.5 rounded-lg bg-white/[0.07] hover:bg-white/[0.12] text-[13px] font-medium text-[#e4e4ec] inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
              >
                <RefreshCw
                  className={`h-3.5 w-3.5 ${checkingOnline ? "animate-spin" : ""}`}
                />
                <span>Retry</span>
              </button>
            </div>
          </section>
        ) : error ? (
          <div className="p-4 rounded-xl bg-rose-500/10 border border-rose-500/25 flex items-center justify-between gap-4">
            <span className="text-[13.5px] text-rose-200">{error}</span>
            <button
              type="button"
              onClick={() => loadHome(ott, true)}
              className="btn-press px-3.5 py-1.5 rounded-lg bg-rose-500/20 hover:bg-rose-500/30 text-[12.5px] font-medium text-rose-100 cursor-pointer"
            >
              Retry
            </button>
          </div>
        ) : null}

        {/* Inline playable Downloads shelf when offline */}
        {isOffline && playableDownloads.length > 0 && (
          <section className="space-y-3">
            <div className="flex items-center justify-between gap-3">
              <div className="flex items-baseline gap-2.5">
                <h2 className="font-display text-[17px] font-semibold text-[#f4f4f6]">
                  Downloaded & ready to play
                </h2>
                <span className="font-mono-num text-[12px] text-[#858593]">
                  {playableDownloads.length}
                </span>
              </div>
              <button
                type="button"
                onClick={onOpenDownloads}
                className="text-[12.5px] text-[#9b9ba8] hover:text-[#f4f4f6] cursor-pointer"
              >
                Manage downloads
              </button>
            </div>

            <div className="grid grid-cols-1 sm:grid-cols-2 md:grid-cols-3 lg:grid-cols-4 gap-3.5">
              {playableDownloads.map((d) => {
                const prog = progressByKey.get(`${d.ott}:${d.contentId}`);
                const progDone = prog ? isWatchProgressCompleted(prog) : false;
                const pct =
                  prog && !progDone && prog.durationSec > 0
                    ? Math.min(100, (prog.positionSec / prog.durationSec) * 100)
                    : 0;
                return (
                  <button
                    key={d.id}
                    type="button"
                    onClick={() =>
                      onPlayOffline({
                        ott: d.ott,
                        titleId: d.titleId,
                        contentId: d.contentId,
                        seasonId: prog?.seasonId ?? "",
                        title: d.title,
                        epLabel: d.epLabel,
                        epTitle: prog?.epTitle ?? "",
                        poster: d.poster,
                        backdrop: prog?.backdrop || d.poster,
                        startSec: prog && !progDone ? prog.positionSec : 0,
                        offlineDownloadId: d.id,
                      })
                    }
                    className="card-tile btn-press text-left rounded-xl overflow-hidden bg-[#111115] border border-white/[0.07] cursor-pointer"
                  >
                    <div className="relative aspect-video overflow-hidden">
                      <MediaImage
                        proxyBaseUrl={proxyBaseUrl}
                        src={d.poster}
                        alt={d.title}
                        fallbackLabel={d.title}
                      />
                      <div className="absolute top-2 left-2 flex items-center gap-1.5">
                        <span className="px-1.5 py-0.5 rounded bg-[#08080a]/85 border border-white/[0.12] font-mono-num text-[10px] text-[#d4d4dc] inline-flex items-center gap-1">
                          <HardDrive className="h-2.5 w-2.5" />
                          Offline
                        </span>
                      </div>
                      <div className="card-overlay absolute inset-0 bg-black/40 flex items-center justify-center">
                        <span className="card-overlay-pill h-10 w-10 rounded-full bg-[#f4f4f6] text-[#08080a] flex items-center justify-center">
                          <Play className="h-4 w-4 fill-current translate-x-[1px]" />
                        </span>
                      </div>
                      {pct > 0 && (
                        <div className="absolute bottom-0 inset-x-0 h-[2.5px] bg-white/15">
                          <div
                            className="h-full bg-[#e5a93b]"
                            style={{ width: `${pct}%` }}
                          />
                        </div>
                      )}
                    </div>
                    <div className="px-3 py-2.5">
                      <p className="text-[13px] font-medium text-[#f4f4f6] truncate">
                        {d.title}
                      </p>
                      <p className="text-[11.5px] font-mono-num text-[#858593] truncate">
                        {d.epLabel ? `${d.epLabel} · ` : ""}
                        {formatBytes(d.bytesWritten)}
                      </p>
                    </div>
                  </button>
                );
              })}
            </div>
          </section>
        )}

        {/* Continue Watching */}
        {continueWatching.length > 0 && (
          <section className="space-y-3">
            <div className="flex items-baseline gap-2.5">
              <h2 className="font-display text-[17px] font-semibold text-[#f4f4f6]">
                Continue watching
              </h2>
              <span className="font-mono-num text-[12px] text-[#858593]">
                {continueWatching.length}
              </span>
            </div>

            <div className="flex gap-3.5 overflow-x-auto no-scrollbar pb-1">
              {continueWatching.map((item) => {
                const isUpNext = hasUpNextEpisode(item);
                const targetContentId = isUpNext
                  ? item.nextContentId!
                  : item.contentId;
                const isDownloaded = offlineKeys.has(`${item.ott}:${targetContentId}`);
                const unavailableOffline = isOffline && !isDownloaded;
                const pct =
                  !isUpNext && item.durationSec > 0
                    ? Math.min(100, (item.positionSec / item.durationSec) * 100)
                    : 0;
                const remaining =
                  !isUpNext && item.durationSec > item.positionSec
                    ? formatTime(item.durationSec - item.positionSec)
                    : "";
                const cardImage = isUpNext
                  ? item.nextStillUrl || item.backdrop || item.poster
                  : item.backdrop || item.poster;
                const animeAudio =
                  item.ott === "anime"
                    ? getAnimeAudioFromIds(targetContentId, isUpNext ? item.nextSeasonId || item.seasonId : item.seasonId)
                    : null;
                const audioTag = animeAudio ? `${getAnimeAudioLabel(animeAudio, true)} · ` : "";
                const subtitleLabel = isUpNext
                  ? `Up next · ${audioTag}${formatUpNextEpLabel(item)}`
                  : item.positionSec === 0 && item.durationSec === 0 && item.epLabel
                    ? `Up next · ${audioTag}${item.epLabel}`
                    : `${audioTag}${item.epLabel || "Resume"}`;
                return (
                  <div
                    key={`${item.ott}:${item.contentId}`}
                    className={`card-tile group relative w-[272px] shrink-0 rounded-xl overflow-hidden bg-[#111115] border border-white/[0.07] ${
                      unavailableOffline ? "opacity-50" : ""
                    }`}
                  >
                    <button
                      type="button"
                      onClick={() => onResumeProgress(item)}
                      className="block w-full text-left cursor-pointer"
                    >
                      <div className="relative aspect-video overflow-hidden">
                        <MediaImage
                          proxyBaseUrl={proxyBaseUrl}
                          src={cardImage}
                          alt={item.title}
                          fallbackLabel={item.title}
                        />
                        <div className="absolute top-2 left-2 flex items-center gap-1.5">
                          {isDownloaded && (
                            <span className="px-1.5 py-0.5 rounded bg-[#08080a]/85 border border-white/[0.12] font-mono-num text-[10px] text-[#d4d4dc] inline-flex items-center gap-1">
                              <HardDrive className="h-2.5 w-2.5" />
                              Offline
                            </span>
                          )}
                        </div>
                        <div className="card-overlay absolute inset-0 bg-black/40 flex items-center justify-center">
                          <span className="card-overlay-pill h-10 w-10 rounded-full bg-[#f4f4f6] text-[#08080a] flex items-center justify-center">
                            <Play className="h-4 w-4 fill-current translate-x-[1px]" />
                          </span>
                        </div>
                        {pct > 0 && (
                          <div className="absolute bottom-0 inset-x-0 h-[2.5px] bg-white/15">
                            <div
                              className="h-full bg-[#e5a93b]"
                              style={{ width: `${pct}%` }}
                            />
                          </div>
                        )}
                      </div>
                      <div className="px-3 py-2.5">
                        <p className="text-[13px] font-medium text-[#f4f4f6] truncate">
                          {item.title}
                        </p>
                        <p className="text-[11.5px] text-[#858593] truncate">
                          {subtitleLabel}
                          {remaining ? (
                            <span className="font-mono-num">
                              {" "}
                              · {remaining} left
                            </span>
                          ) : (
                            ""
                          )}
                        </p>
                      </div>
                    </button>
                    <div className="card-overlay absolute top-2 right-2 flex items-center gap-1">
                      {!isOffline && (
                        <button
                          type="button"
                          title={activeTv ? `Cast to ${activeTv.name}` : "Cast to Mirror TV"}
                          aria-label={`Cast ${item.title} to TV`}
                          onClick={() => onCastProgress(item)}
                          className={`h-6 w-6 rounded-full bg-[#08080a]/90 flex items-center justify-center cursor-pointer ${
                            activeTv && tvReachable
                              ? "text-[#e5a93b] hover:text-[#f3ca74]"
                              : "text-[#9b9ba8] hover:text-white"
                          }`}
                        >
                          <Cast className="h-3 w-3" />
                        </button>
                      )}
                      <button
                        type="button"
                        title="Open title details"
                        aria-label={`Details for ${item.title}`}
                        onClick={() => onOpenTitle(item.ott, item.titleId)}
                        className="h-6 w-6 rounded-full bg-[#08080a]/90 text-[#9b9ba8] hover:text-white flex items-center justify-center cursor-pointer"
                      >
                        <Info className="h-3 w-3" />
                      </button>
                      <button
                        type="button"
                        title="Remove from Continue watching"
                        aria-label={`Remove ${item.title} from Continue watching`}
                        onClick={() => onRemoveContinue(item.ott, item.titleId)}
                        className="h-6 w-6 rounded-full bg-[#08080a]/90 text-[#9b9ba8] hover:text-white flex items-center justify-center cursor-pointer"
                      >
                        <X className="h-3.5 w-3.5" />
                      </button>
                    </div>
                  </div>
                );
              })}
            </div>
          </section>
        )}

        {/* Global Movie Discovery (non-anime only, after Continue Watching & before ordinary rails) */}
        {!isOffline && !isAnimeOtt(ott) && (
          <MovieDiscoverySection
            proxyBaseUrl={proxyBaseUrl}
            loadMovies={api.getDiscoveryMovies}
            searchCatalog={api.searchCatalog}
            onOpenTitle={onOpenTitle}
            onPrefetchTitle={prefetchTitle}
            onPreviewOpenChange={onDiscoveryPreviewChange}
            variant="desktop"
          />
        )}

        {/* Personalized Mood Shelves */}
        {!isOffline &&
          shelves.map((shelf) => (
            <PersonalizedRail
              key={shelf.id}
              shelf={shelf}
              proxyBaseUrl={proxyBaseUrl}
              onOpenItem={(item) => {
                api.recordRecommendationOpen(
                  item.imdbId,
                  item.ott,
                  item.id,
                  item.topAspect,
                );
                onOpenTitle(item.ott, item.id);
              }}
              onDismiss={(item) => handleDismissShelfItem(shelf.id, item)}
            />
          ))}

        {/* Catalog Rails */}
        {loading && !home ? (
          <div className="space-y-9">
            {[0, 1, 2].map((i) => (
              <div key={i} className="space-y-3">
                <div className="h-4.5 w-44 rounded skeleton-shimmer" />
                <div className="flex gap-3.5 overflow-hidden">
                  {[0, 1, 2, 3, 4].map((j) => (
                    <div
                      key={j}
                      className={`${
                        ott === "anime"
                          ? "w-[164px] aspect-[2/3]"
                          : "w-[244px] aspect-video"
                      } shrink-0 rounded-xl skeleton-shimmer border border-white/[0.05]`}
                    />
                  ))}
                </div>
              </div>
            ))}
          </div>
        ) : (
          home?.rows.map((row, idx) => (
            <MediaRow
              key={`${row.title}-${idx}`}
              row={row}
              proxyBaseUrl={proxyBaseUrl}
              onOpenTitle={onOpenTitle}
              onPrefetchTitle={prefetchTitle}
            />
          ))
        )}
      </div>
    </div>
  );
}

const PersonalizedRail = memo(function PersonalizedRail({
  shelf,
  proxyBaseUrl,
  onOpenItem,
  onDismiss,
}: {
  shelf: DiscoverShelf;
  proxyBaseUrl: string;
  onOpenItem: (item: RecommendedTitle) => void;
  onDismiss: (item: RecommendedTitle) => void;
}) {
  const scrollerRef = useRef<HTMLDivElement | null>(null);
  const scrollBy = (dir: number) => {
    const el = scrollerRef.current;
    if (!el) return;
    el.scrollBy({ left: dir * el.clientWidth * 0.82, behavior: "smooth" });
  };

  return (
    <section
      className="space-y-3 group/rail"
      style={{ contentVisibility: "auto", containIntrinsicSize: "auto 240px" }}
    >
      <div className="flex items-center justify-between gap-4">
        <div className="flex items-baseline gap-2.5 min-w-0">
          <h2 className="font-display text-[17px] font-semibold text-[#f4f4f6] truncate">
            {shelf.title}
          </h2>
          {shelf.subtitle && (
            <span className="text-[12px] text-[#858593] truncate">
              {shelf.subtitle}
            </span>
          )}
        </div>
        <div className="flex items-center gap-1 opacity-0 group-hover/rail:opacity-100 transition-opacity duration-150 shrink-0">
          <button
            type="button"
            onClick={() => scrollBy(-1)}
            aria-label="Scroll left"
            className="btn-press h-7 w-7 rounded-md bg-white/[0.05] hover:bg-white/[0.11] text-[#d4d4dc] flex items-center justify-center cursor-pointer"
          >
            <ChevronLeft className="h-4 w-4" />
          </button>
          <button
            type="button"
            onClick={() => scrollBy(1)}
            aria-label="Scroll right"
            className="btn-press h-7 w-7 rounded-md bg-white/[0.05] hover:bg-white/[0.11] text-[#d4d4dc] flex items-center justify-center cursor-pointer"
          >
            <ChevronRight className="h-4 w-4" />
          </button>
        </div>
      </div>

      <div
        ref={scrollerRef}
        className="flex gap-3 overflow-x-auto no-scrollbar pb-1"
      >
        {shelf.items.map((item) => (
          <div
            key={`${item.ott}-${item.id}`}
            className="card-tile group relative w-[260px] shrink-0 rounded-xl overflow-hidden bg-[#111115] border border-white/[0.07]"
          >
            <button
              type="button"
              onMouseEnter={() => api.prefetchTitle(item.ott, item.id)}
              onClick={() => onOpenItem(item)}
              className="block w-full text-left cursor-pointer"
            >
              <div className="relative aspect-video overflow-hidden bg-[#0c0c10]">
                <MediaImage
                  proxyBaseUrl={proxyBaseUrl}
                  src={item.poster}
                  alt={item.title}
                  fallbackLabel={item.title}
                />
                <div className="absolute top-2 left-2 flex items-center gap-1.5">
                  {item.imdbRating > 0 && (
                    <span className="px-1.5 py-0.5 rounded bg-[#08080a]/85 border border-white/[0.1] font-mono-num text-[10px] text-amber-200 inline-flex items-center gap-0.5">
                      <Star className="h-2.5 w-2.5 fill-amber-300 text-amber-300" />
                      {item.imdbRating.toFixed(1)}
                    </span>
                  )}
                </div>
                <div className="card-overlay absolute inset-0 bg-black/35 flex items-end justify-end p-2.5">
                  <span className="card-overlay-pill h-8 w-8 rounded-full bg-[#f4f4f6] text-[#08080a] flex items-center justify-center">
                    <Play className="h-3.5 w-3.5 fill-current translate-x-[1px]" />
                  </span>
                </div>
              </div>
              <div className="px-3 py-2.5 space-y-0.5 min-w-0">
                <div className="flex items-baseline justify-between gap-2">
                  <p className="text-[13px] font-medium text-[#f4f4f6] truncate">
                    {item.title}
                  </p>
                  {item.year && (
                    <span className="font-mono-num text-[11px] text-[#858593] shrink-0">
                      {item.year.slice(0, 4)}
                    </span>
                  )}
                </div>
                {item.reasons.length > 0 && (
                  <p className="text-[11.5px] text-[#858593] truncate">
                    {item.reasons.slice(0, 2).join(" · ")}
                  </p>
                )}
              </div>
            </button>
            <button
              type="button"
              title="Not for me"
              aria-label={`Hide ${item.title}`}
              onClick={() => onDismiss(item)}
              className="card-overlay absolute top-2 right-2 h-6 w-6 rounded-full bg-[#08080a]/90 text-[#9b9ba8] hover:text-white flex items-center justify-center cursor-pointer"
            >
              <X className="h-3.5 w-3.5" />
            </button>
          </div>
        ))}
      </div>
    </section>
  );
});
