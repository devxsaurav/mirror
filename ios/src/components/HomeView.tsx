import { useRef, useState } from "react";
import { Bookmark, ChevronRight, Info, Loader2, Play, RefreshCw, X } from "lucide-react";
import {
  buildContinueWatchingTarget,
  formatTime,
  formatUpNextEpLabel,
  getAnimeAudioFromIds,
  getAnimeAudioLabel,
  hasUpNextEpisode,
  isAnimeOtt,
  proxyImg,
  resolveWatchProgressMs,
  type ActivePlaybackTarget,
  type DiscoverShelf,
  type Home,
  type Ott,
  type Slide,
  type WatchlistItem,
  type WatchProgress,
} from "@mirror/client";
import { MediaImage, MediaRow, MirrorLogo, MovieDiscoverySection, PosterCard } from "@mirror/ui";
import { api } from "../api";
import { isPortraitPosterUrl, isVerticalMediaRow } from "../layout";

interface HomeViewProps {
  ott: Ott;
  onSelectOtt: (ott: Ott) => void;
  home: Home | null;
  loading: boolean;
  error: string | null;
  proxyBaseUrl: string;
  continueWatching: WatchProgress[];
  watchlist: WatchlistItem[];
  discoverShelves: DiscoverShelf[];
  isRegular: boolean;
  onRefresh: () => Promise<void>;
  onOpenTitle: (ott: Ott, id: string) => void;
  onPrefetchTitle: (ott: Ott, id: string) => void;
  onPlayTarget: (target: ActivePlaybackTarget) => void;
  onPlayHeroNow: (ott: Ott, id: string) => Promise<void>;
  onToggleHeroBookmark: (slide: Slide) => Promise<void>;
  onRemoveContinueWatching: (ott: Ott, titleId: string) => void;
}

const OTT_TABS: { id: Ott; label: string }[] = [
  { id: "nf", label: "Netflix" },
  { id: "pv", label: "Prime" },
  { id: "hs", label: "Hotstar" },
  { id: "anime", label: "Anime" },
];

export function HomeView({
  ott,
  onSelectOtt,
  home,
  loading,
  error,
  proxyBaseUrl,
  continueWatching,
  watchlist,
  discoverShelves,
  isRegular,
  onRefresh,
  onOpenTitle,
  onPrefetchTitle,
  onPlayTarget,
  onPlayHeroNow,
  onToggleHeroBookmark,
  onRemoveContinueWatching,
}: HomeViewProps) {
  const scrollRef = useRef<HTMLDivElement | null>(null);
  const touchStartYRef = useRef<number | null>(null);
  const touchStartXRef = useRef<number | null>(null);
  const touchIgnoredRef = useRef<boolean>(false);
  const [pullOffset, setPullOffset] = useState(0);
  const [refreshing, setRefreshing] = useState(false);
  const [heroIdx, setHeroIdx] = useState(0);
  const [startingHeroId, setStartingHeroId] = useState<string | null>(null);
  const [togglingBookmarkKey, setTogglingBookmarkKey] = useState<string | null>(null);
  const [failedHeroImgKey, setFailedHeroImgKey] = useState<string | null>(null);
  const [failedHeroLogoKey, setFailedHeroLogoKey] = useState<string | null>(null);
  const [discoveryRefreshNonce, setDiscoveryRefreshNonce] = useState(0);

  const slides = home?.slider ?? [];
  const activeSlide = slides[heroIdx % Math.max(1, slides.length)] ?? slides[0];
  const activeSlideKey = activeSlide ? `${activeSlide.ott}:${activeSlide.id}` : null;
  const isStartingActiveHero = activeSlideKey !== null && startingHeroId === activeSlideKey;
  const isTogglingActiveBookmark =
    activeSlideKey !== null && togglingBookmarkKey === activeSlideKey;
  const isActiveSlideBookmarked = Boolean(
    activeSlide &&
      watchlist.some((w) => w.ott === activeSlide.ott && w.titleId === activeSlide.id),
  );
  const activeSlideOttLabel =
    OTT_TABS.find((t) => t.id === activeSlide?.ott)?.label ?? "Featured";

  const triggerRefresh = async () => {
    if (refreshing) return;
    setRefreshing(true);
    setDiscoveryRefreshNonce((n) => n + 1);
    try {
      await onRefresh();
    } finally {
      setRefreshing(false);
      setPullOffset(0);
    }
  };

  const handleTouchStart = (e: React.TouchEvent) => {
    const target = e.target as HTMLElement | null;
    const insideHorizontalCarousel = Boolean(target?.closest(".overflow-x-auto"));
    if (
      !insideHorizontalCarousel &&
      (scrollRef.current?.scrollTop ?? 0) <= 0 &&
      e.touches.length === 1
    ) {
      touchStartYRef.current = e.touches[0].clientY;
      touchStartXRef.current = e.touches[0].clientX;
      touchIgnoredRef.current = false;
    } else {
      touchStartYRef.current = null;
      touchStartXRef.current = null;
      touchIgnoredRef.current = true;
    }
  };

  const handleTouchMove = (e: React.TouchEvent) => {
    if (
      touchIgnoredRef.current ||
      touchStartYRef.current === null ||
      touchStartXRef.current === null ||
      refreshing ||
      e.touches.length !== 1
    ) {
      return;
    }
    const deltaY = e.touches[0].clientY - touchStartYRef.current;
    const deltaX = e.touches[0].clientX - touchStartXRef.current;
    if (Math.abs(deltaX) > Math.abs(deltaY)) {
      touchIgnoredRef.current = true;
      setPullOffset(0);
      return;
    }
    if (deltaY > 0 && (scrollRef.current?.scrollTop ?? 0) <= 0) {
      setPullOffset(Math.min(72, deltaY * 0.45));
    } else {
      setPullOffset(0);
    }
  };

  const handleTouchEnd = () => {
    if (!touchIgnoredRef.current && pullOffset >= 52 && !refreshing) {
      void triggerRefresh();
    } else {
      setPullOffset(0);
    }
    touchStartYRef.current = null;
    touchStartXRef.current = null;
    touchIgnoredRef.current = false;
  };

  const handleTouchCancel = () => {
    setPullOffset(0);
    touchStartYRef.current = null;
    touchStartXRef.current = null;
    touchIgnoredRef.current = false;
  };

  return (
    <div className="h-full flex flex-col overflow-hidden">
      <header className="ios-header-bar shrink-0 border-b border-white/[0.065] px-4 pb-2.5 z-20">
        <div className="flex items-center justify-between gap-2 pt-2">
          {!isRegular && (
            <div className="flex items-center gap-2 shrink-0">
              <MirrorLogo className="h-6 w-6" />
              <span className="hidden sm:inline font-display text-[16px] font-semibold tracking-tight">
                Mirror
              </span>
            </div>
          )}

          <div
            role="tablist"
            aria-label="Streaming platform"
            className="flex items-center bg-[#111115] border border-white/[0.075] rounded-xl p-1 gap-0.5 flex-1 max-w-[360px]"
          >
            {OTT_TABS.map((tab) => {
              const active = ott === tab.id;
              return (
                <button
                  key={tab.id}
                  type="button"
                  role="tab"
                  aria-selected={active}
                  onClick={() => {
                    setHeroIdx(0);
                    onSelectOtt(tab.id);
                  }}
                  className={`btn-press flex-1 min-h-[44px] px-2 rounded-lg text-[12.5px] sm:text-[13px] font-medium whitespace-nowrap cursor-pointer ${
                    active ? "bg-[#f4f4f6] text-[#08080a] font-semibold" : "text-[#9b9ba8]"
                  }`}
                >
                  {tab.label}
                </button>
              );
            })}
          </div>

          <button
            type="button"
            onClick={() => void triggerRefresh()}
            disabled={refreshing}
            aria-label="Refresh catalog"
            className="btn-press shrink-0 min-h-[44px] min-w-[44px] rounded-xl bg-white/[0.05] text-[#d4d4dc] flex items-center justify-center cursor-pointer disabled:opacity-50"
          >
            <RefreshCw className={`h-4 w-4 ${refreshing ? "animate-spin" : ""}`} />
          </button>
        </div>
      </header>

      <div
        ref={scrollRef}
        onTouchStart={handleTouchStart}
        onTouchMove={handleTouchMove}
        onTouchEnd={handleTouchEnd}
        onTouchCancel={handleTouchCancel}
        className="flex-1 overflow-y-auto scroll-touch"
      >
        {(pullOffset > 6 || refreshing) && (
          <div
            className="flex items-center justify-center text-[12px] text-[#9b9ba8] gap-2 transition-[height] duration-150 overflow-hidden"
            style={{ height: refreshing ? 40 : pullOffset }}
          >
            <Loader2 className={`h-4 w-4 ${refreshing ? "animate-spin" : ""}`} />
            <span>{refreshing ? "Refreshing…" : pullOffset >= 52 ? "Release to refresh" : "Pull to refresh"}</span>
          </div>
        )}

        {error && home && (
          <div
            role="alert"
            className="mx-4 sm:mx-6 mt-3 rounded-xl bg-rose-500/10 border border-rose-400/25 px-3.5 py-2.5 flex items-center justify-between gap-3"
          >
            <span className="text-[12.5px] text-rose-200 line-clamp-2 min-w-0">
              Refresh failed: {error}
            </span>
            <button
              type="button"
              disabled={refreshing}
              onClick={() => void triggerRefresh()}
              className="btn-press shrink-0 min-h-[36px] px-3 rounded-lg bg-white/[0.1] text-[12px] font-semibold text-[#f4f4f6] cursor-pointer disabled:opacity-50"
            >
              Retry
            </button>
          </div>
        )}

        {activeSlide && (
          <section className="relative h-[340px] sm:h-[380px] w-full overflow-hidden bg-[#0c0c10]">
            {activeSlide.img && failedHeroImgKey !== activeSlideKey ? (
              <img
                key={activeSlideKey}
                src={proxyImg(proxyBaseUrl, activeSlide.img)}
                alt=""
                decoding="async"
                onError={() => setFailedHeroImgKey(activeSlideKey)}
                className="animate-hero-img w-full h-full object-cover object-[50%_20%]"
              />
            ) : (
              <div className="w-full h-full bg-gradient-to-br from-[#1b1b24] via-[#111115] to-[#08080a]" />
            )}
            <div className="absolute inset-0 bg-gradient-to-t from-[#08080a] via-[#08080a]/45 to-[#08080a]/25" />

            <div className="absolute inset-x-0 bottom-0 p-4 sm:p-6 flex flex-col gap-3">
              {activeSlide.rating && (
                <div className="flex items-center gap-2">
                  <span className="px-1.5 py-0.5 rounded text-[11px] font-mono-num bg-[#08080a]/85 border border-white/[0.1] text-[#d4d4dc]">
                    {activeSlide.rating}
                  </span>
                </div>
              )}

              {activeSlide.logo && failedHeroLogoKey !== activeSlideKey ? (
                <img
                  key={`logo-${activeSlideKey}`}
                  src={proxyImg(proxyBaseUrl, activeSlide.logo)}
                  alt={`${activeSlideOttLabel} featured spotlight`}
                  onError={() => setFailedHeroLogoKey(activeSlideKey)}
                  className="max-h-14 max-w-[260px] object-contain object-left"
                />
              ) : (
                <h1 className="font-display text-[22px] sm:text-[26px] font-semibold tracking-tight text-[#f4f4f6] line-clamp-2">
                  {activeSlide.title?.trim() || `${activeSlideOttLabel} Spotlight`}
                </h1>
              )}

              {activeSlide.desc && (
                <p className="text-[13px] leading-[1.5] text-[#c8c8d2] line-clamp-2 max-w-[54ch]">
                  {activeSlide.desc}
                </p>
              )}

              <div className="flex items-center gap-2.5 pt-0.5">
                <button
                  type="button"
                  disabled={startingHeroId !== null}
                  onClick={async () => {
                    const key = `${activeSlide.ott}:${activeSlide.id}`;
                    setStartingHeroId(key);
                    try {
                      await onPlayHeroNow(activeSlide.ott, activeSlide.id);
                    } finally {
                      setStartingHeroId((curr) => (curr === key ? null : curr));
                    }
                  }}
                  className="btn-press min-h-[44px] px-5 rounded-xl bg-[#f4f4f6] text-[#08080a] font-semibold text-[14px] flex items-center gap-2 cursor-pointer disabled:opacity-60"
                >
                  {isStartingActiveHero ? (
                    <Loader2 className="h-4 w-4 animate-spin" />
                  ) : (
                    <Play className="h-4 w-4 fill-current" />
                  )}
                  <span>{isStartingActiveHero ? "Starting…" : "Watch"}</span>
                </button>
                <button
                  type="button"
                  disabled={isTogglingActiveBookmark}
                  onClick={async () => {
                    const key = `${activeSlide.ott}:${activeSlide.id}`;
                    setTogglingBookmarkKey(key);
                    try {
                      await onToggleHeroBookmark(activeSlide);
                    } finally {
                      setTogglingBookmarkKey((curr) => (curr === key ? null : curr));
                    }
                  }}
                  aria-label={isActiveSlideBookmarked ? "Remove from Watchlist" : "Add to Watchlist"}
                  aria-pressed={isActiveSlideBookmarked}
                  className={`btn-press min-h-[44px] min-w-[44px] rounded-xl border flex items-center justify-center cursor-pointer disabled:opacity-60 ${
                    isActiveSlideBookmarked
                      ? "bg-[#e5a93b]/15 border-[#e5a93b]/45 text-[#e5a93b]"
                      : "bg-[#14141a]/90 border-white/[0.12] text-[#f4f4f6]"
                  }`}
                >
                  <Bookmark
                    className={`h-4.5 w-4.5 ${isActiveSlideBookmarked ? "fill-current" : ""}`}
                  />
                </button>
                <button
                  type="button"
                  onClick={() => onOpenTitle(activeSlide.ott, activeSlide.id)}
                  className="btn-press min-h-[44px] px-4 rounded-xl bg-[#14141a]/90 border border-white/[0.12] text-[#f4f4f6] font-medium text-[14px] flex items-center gap-2 cursor-pointer"
                >
                  <Info className="h-4 w-4" />
                  <span>Details</span>
                </button>
                {slides.length > 1 && (
                  <button
                    type="button"
                    onClick={() => setHeroIdx((i) => (i + 1) % slides.length)}
                    aria-label="Next spotlight"
                    className="btn-press ml-auto min-h-[44px] min-w-[44px] rounded-xl bg-[#111115]/85 border border-white/[0.1] text-[#e4e4ec] flex items-center justify-center cursor-pointer"
                  >
                    <ChevronRight className="h-4.5 w-4.5" />
                  </button>
                )}
              </div>
            </div>
          </section>
        )}

        <div className="px-4 sm:px-6 py-5 space-y-7 pb-10">
          {continueWatching.length > 0 && (
            <section className="space-y-3">
              <div className="flex items-baseline justify-between">
                <h2 className="font-display text-[17px] font-semibold text-[#f4f4f6]">
                  Continue Watching
                </h2>
                <span className="font-mono-num text-[12px] text-[#838391]">
                  {continueWatching.length}
                </span>
              </div>
              <div className="flex gap-3 overflow-x-auto no-scrollbar pb-1">
                {continueWatching.map((item) => {
                  const isUpNext = hasUpNextEpisode(item);
                  const { positionMs, durationMs } = resolveWatchProgressMs(item);
                  const pct =
                    !isUpNext && durationMs > 0
                      ? Math.min(100, Math.round((positionMs / durationMs) * 100))
                      : 0;
                  const animeAudio = isAnimeOtt(item.ott)
                    ? getAnimeAudioFromIds(
                        isUpNext ? item.nextContentId || item.contentId : item.contentId,
                        isUpNext ? item.nextSeasonId || item.seasonId : item.seasonId,
                      )
                    : null;
                  const animeAudioTag = animeAudio ? ` · ${getAnimeAudioLabel(animeAudio, true)}` : "";
                  const subtitle = isUpNext
                    ? `Up next · ${formatUpNextEpLabel(item)}${animeAudioTag}`
                    : item.epLabel
                      ? `${item.epLabel}${animeAudioTag} · ${formatTime(positionMs / 1000)}`
                      : `${formatTime(positionMs / 1000)}${animeAudioTag}`;
                  const imgSrc =
                    isUpNext && item.nextStillUrl
                      ? item.nextStillUrl
                      : item.backdrop || item.poster;
                  const topCrop = isPortraitPosterUrl(imgSrc);

                  return (
                    <div
                      key={`${item.ott}-${item.titleId}`}
                      className="w-[240px] shrink-0 rounded-xl bg-[#111115] border border-white/[0.08] overflow-hidden"
                    >
                      <div className="relative aspect-video bg-[#17171d]">
                        <button
                          type="button"
                          onClick={() => onPlayTarget(buildContinueWatchingTarget(item))}
                          className="w-full h-full block cursor-pointer"
                        >
                          <MediaImage
                            proxyBaseUrl={proxyBaseUrl}
                            src={imgSrc}
                            alt={item.title}
                            fallbackLabel={item.title}
                            className={topCrop ? "object-top" : undefined}
                          />
                          <div className="absolute inset-0 bg-gradient-to-t from-black/75 via-transparent to-transparent" />
                          <span className="absolute bottom-2.5 left-2.5 h-8 w-8 rounded-full bg-[#f4f4f6] text-[#08080a] flex items-center justify-center shadow">
                            <Play className="h-3.5 w-3.5 fill-current translate-x-[0.5px]" />
                          </span>
                          {isUpNext && (
                            <span className="absolute top-2 left-2 px-2 py-0.5 rounded-md text-[10.5px] font-semibold bg-[#e5a93b] text-[#08080a]">
                              Up Next
                            </span>
                          )}
                          {pct > 0 && (
                            <div className="absolute bottom-0 inset-x-0 h-[3px] bg-white/20">
                              <div className="h-full bg-[#e5a93b]" style={{ width: `${pct}%` }} />
                            </div>
                          )}
                        </button>
                        <button
                          type="button"
                          onClick={() => onRemoveContinueWatching(item.ott, item.titleId)}
                          aria-label={`Remove ${item.title} from Continue Watching`}
                          className="btn-press absolute top-0.5 right-0.5 min-h-[44px] min-w-[44px] flex items-center justify-center cursor-pointer"
                        >
                          <span className="h-7 w-7 rounded-full bg-black/70 text-[#d4d4dc] flex items-center justify-center">
                            <X className="h-3.5 w-3.5" />
                          </span>
                        </button>
                      </div>

                      <button
                        type="button"
                        onClick={() => onOpenTitle(item.ott, item.titleId)}
                        className="w-full min-h-[48px] px-3 py-2 text-left cursor-pointer"
                      >
                        <div className="text-[13.5px] font-medium text-[#f4f4f6] truncate">
                          {item.title}
                        </div>
                        <div className="text-[11.5px] font-mono-num text-[#9b9ba8] truncate">
                          {subtitle}
                        </div>
                      </button>
                    </div>
                  );
                })}
              </div>
            </section>
          )}

          {!isAnimeOtt(ott) && (
            <MovieDiscoverySection
              proxyBaseUrl={proxyBaseUrl}
              loadMovies={api.getDiscoveryMovies}
              searchCatalog={api.searchCatalog}
              onOpenTitle={onOpenTitle}
              onPrefetchTitle={onPrefetchTitle}
              variant="ios"
              refreshNonce={discoveryRefreshNonce}
            />
          )}

          {watchlist.length > 0 && (
            <section className="space-y-3">
              <div className="flex items-center gap-2">
                <Bookmark className="h-4 w-4 text-[#e5a93b]" />
                <h2 className="font-display text-[17px] font-semibold text-[#f4f4f6]">Watchlist</h2>
                <span className="font-mono-num text-[12px] text-[#838391]">{watchlist.length}</span>
              </div>
              <div className="flex gap-3 overflow-x-auto no-scrollbar pb-1">
                {watchlist.map((w) => (
                  <button
                    key={`${w.ott}-${w.titleId}`}
                    type="button"
                    onMouseEnter={() => onPrefetchTitle(w.ott, w.titleId)}
                    onClick={() => onOpenTitle(w.ott, w.titleId)}
                    className="card-tile btn-press w-[216px] sm:w-[244px] shrink-0 text-left rounded-xl overflow-hidden bg-[#111115] border border-white/[0.08] cursor-pointer"
                  >
                    <div className="relative aspect-video bg-[#17171d]">
                      <MediaImage
                        proxyBaseUrl={proxyBaseUrl}
                        src={w.backdrop || w.poster}
                        alt={w.title}
                        fallbackLabel={w.title}
                        className={isPortraitPosterUrl(w.backdrop || w.poster) ? "object-top" : undefined}
                      />
                    </div>
                    <div className="px-3 py-2 min-w-0">
                      <div className="text-[13px] font-medium text-[#f4f4f6] truncate">
                        {w.title}
                      </div>
                      {(w.year || w.kind) && (
                        <div className="text-[11px] font-mono-num text-[#838391] truncate">
                          {w.year || w.kind}
                        </div>
                      )}
                    </div>
                  </button>
                ))}
              </div>
            </section>
          )}

          {discoverShelves.map((shelf) => (
            <section key={shelf.id} className="space-y-3">
              <div>
                <h2 className="font-display text-[17px] font-semibold text-[#f4f4f6]">
                  {shelf.title}
                </h2>
                {shelf.subtitle && (
                  <p className="text-[12px] text-[#838391]">{shelf.subtitle}</p>
                )}
              </div>
              <div className="flex gap-3 overflow-x-auto no-scrollbar pb-1">
                {shelf.items.map((item) => (
                  <PosterCard
                    key={`${item.ott}-${item.id}`}
                    item={{ id: item.id, ott: item.ott, poster: item.poster }}
                    proxyBaseUrl={proxyBaseUrl}
                    vertical={item.ott === "anime" || isPortraitPosterUrl(item.poster)}
                    onSelect={onOpenTitle}
                    onPrefetch={onPrefetchTitle}
                  />
                ))}
              </div>
            </section>
          ))}

          {loading && !home && (
            <div className="space-y-5">
              {[0, 1, 2].map((i) => (
                <div key={i} className="space-y-2.5">
                  <div className="h-5 w-40 rounded skeleton-shimmer" />
                  <div className="flex gap-3 overflow-hidden">
                    {[0, 1, 2, 3].map((j) => (
                      <div
                        key={j}
                        className={`${
                          ott === "anime"
                            ? "w-[144px] sm:w-[164px] aspect-[2/3]"
                            : "w-[216px] sm:w-[244px] aspect-video"
                        } rounded-xl skeleton-shimmer shrink-0`}
                      />
                    ))}
                  </div>
                </div>
              ))}
            </div>
          )}

          {error && !home && (
            <div className="rounded-xl bg-[#111115] border border-white/[0.08] p-5 text-center space-y-3">
              <p className="text-[13.5px] text-[#c8c8d2]">{error}</p>
              <button
                type="button"
                onClick={() => void triggerRefresh()}
                className="btn-press min-h-[44px] px-4 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13.5px] font-semibold cursor-pointer"
              >
                Retry
              </button>
            </div>
          )}

          {home?.rows.map((row, idx) => (
            <MediaRow
              key={`${home.ott}-${row.title}-${idx}`}
              row={row}
              proxyBaseUrl={proxyBaseUrl}
              vertical={isVerticalMediaRow(row)}
              onOpenTitle={onOpenTitle}
              onPrefetchTitle={onPrefetchTitle}
            />
          ))}
        </div>
      </div>
    </div>
  );
}
