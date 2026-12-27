import { useExitPresence } from "@mirror/ui";
import { AnimeArtwork } from "./AnimeArtwork";
import { useEffect, useMemo, useRef, useState } from "react";
import {
  AlertCircle,
  Bookmark,
  ChevronLeft,
  ChevronRight,
  ExternalLink,
  Info,
  Loader2,
  MoreHorizontal,
  Play,
  RefreshCw,
  Trash2,
  WifiOff,
  X,
} from "lucide-react";
import {
  buildContinueWatchingTarget,
  formatUpNextEpLabel,
  getAnimeAudioFromIds,
  getAnimeAudioLabel,
  hasUpNextEpisode,
  isAnimeOtt,
  usesPosterArt,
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
import { MediaImage, MediaRow, MirrorLogo, PosterCard } from "@mirror/ui";
import { Avatar } from "../profiles/Avatar";
import { useProfiles } from "../profiles/context";
import { formatUserError } from "../errors";
import {
  formatRemainingLabel,
  isPortraitPosterUrl,
  isVerticalMediaRow,
} from "../layout";
import { DiscordMark } from "./DiscordInviteModal";

interface HomeViewProps {
  ott: Ott;
  onSelectOtt: (ott: Ott) => void;
  home: Home | null;
  loading: boolean;
  error: string | null;
  isOnline?: boolean;
  proxyBaseUrl: string;
  continueWatching: WatchProgress[];
  watchlist: WatchlistItem[];
  discoverShelves: DiscoverShelf[];
  isRegular: boolean;
  showCommunityCard?: boolean;
  discordInviteAvailable?: boolean;
  onOpenCommunity?: () => void;
  onJoinDiscord?: () => void;
  onDismissCommunityCard?: () => void;
  onOpenDownloads?: () => void;
  onOpenWatchlist?: () => void;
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
  { id: "vega", label: "VegaPlay" },
];

const FOCUS_RING =
  "focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60";

export function HomeView({
  ott,
  onSelectOtt,
  home,
  loading,
  error,
  isOnline = true,
  proxyBaseUrl,
  continueWatching,
  watchlist,
  discoverShelves,
  isRegular,
  showCommunityCard = false,
  discordInviteAvailable = false,
  onOpenCommunity,
  onJoinDiscord,
  onDismissCommunityCard,
  onOpenDownloads,
  onOpenWatchlist,
  onRefresh,
  onOpenTitle,
  onPrefetchTitle,
  onPlayTarget,
  onPlayHeroNow,
  onToggleHeroBookmark,
  onRemoveContinueWatching,
}: HomeViewProps) {
  const profiles = useProfiles();
  const scrollRef = useRef<HTMLDivElement | null>(null);
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const touchStartYRef = useRef<number | null>(null);
  const touchStartXRef = useRef<number | null>(null);
  const touchIgnoredRef = useRef<boolean>(false);
  const heroTouchStartXRef = useRef<number | null>(null);
  const heroTouchStartYRef = useRef<number | null>(null);
  const heroSwipeLockedRef = useRef<boolean>(false);
  const [pullOffset, setPullOffset] = useState(0);
  const [refreshing, setRefreshing] = useState(false);
  const [heroIdx, setHeroIdx] = useState(0);
  const [startingHeroId, setStartingHeroId] = useState<string | null>(null);
  const [togglingBookmarkKey, setTogglingBookmarkKey] = useState<string | null>(null);
  const [failedHeroImgKey, setFailedHeroImgKey] = useState<string | null>(null);
  const [failedHeroLogoKey, setFailedHeroLogoKey] = useState<string | null>(null);
  const [openCwMenuKey, setOpenCwMenuKey] = useState<string | null>(null);
  const menuPresent = useExitPresence(Boolean(openCwMenuKey));
  const lastMenu = useRef<string | null>(null);
  if (openCwMenuKey) lastMenu.current = openCwMenuKey;
  const [showErrorDetails, setShowErrorDetails] = useState(false);

  useEffect(() => {
    if (!openCwMenuKey) return;
    const onPointerDown = (e: PointerEvent) => {
      const target = e.target as HTMLElement | null;
      if (!target?.closest("[data-cw-menu]")) {
        setOpenCwMenuKey(null);
      }
    };
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") setOpenCwMenuKey(null);
    };
    window.addEventListener("pointerdown", onPointerDown);
    window.addEventListener("keydown", onKeyDown);
    return () => {
      window.removeEventListener("pointerdown", onPointerDown);
      window.removeEventListener("keydown", onKeyDown);
    };
  }, [openCwMenuKey]);

  const animePosters = useMemo(() => {
    const posters = new Map<string, string>();
    for (const row of home?.rows ?? []) {
      for (const item of row.items) {
        if (isAnimeOtt(item.ott) && item.poster) posters.set(item.id, item.poster);
      }
    }
    return posters;
  }, [home]);
  const slides = home?.slider ?? [];
  const activeIdx = slides.length > 0 ? heroIdx % slides.length : 0;
  const activeSlide = slides[activeIdx] ?? slides[0];
  const activeSlideKey = activeSlide ? `${activeSlide.ott}:${activeSlide.id}` : null;
  const isStartingActiveHero = activeSlideKey !== null && startingHeroId === activeSlideKey;
  const isTogglingActiveBookmark =
    activeSlideKey !== null && togglingBookmarkKey === activeSlideKey;
  const isActiveSlideBookmarked = Boolean(
    activeSlide &&
      watchlist.some((w) => w.ott === activeSlide.ott && w.titleId === activeSlide.id),
  );
  const activeOttLabel = OTT_TABS.find((t) => t.id === ott)?.label ?? "Catalog";
  const activeSlideOttLabel =
    OTT_TABS.find((t) => t.id === activeSlide?.ott)?.label ?? "Featured";
  const friendlyHomeError = error
    ? formatUserError(error, `Couldn't load ${activeOttLabel}.`)
    : null;
  const isCompletelyEmpty =
    !loading &&
    !error &&
    Boolean(home) &&
    slides.length === 0 &&
    (home?.rows.length ?? 0) === 0 &&
    continueWatching.length === 0 &&
    watchlist.length === 0 &&
    discoverShelves.length === 0;

  const stepHero = (delta: number) => {
    if (slides.length <= 1) return;
    setHeroIdx((i) => (i + delta + slides.length) % slides.length);
  };

  const handleHeroTouchStart = (e: React.TouchEvent) => {
    if (slides.length <= 1 || e.touches.length !== 1) return;
    heroTouchStartXRef.current = e.touches[0].clientX;
    heroTouchStartYRef.current = e.touches[0].clientY;
    heroSwipeLockedRef.current = false;
  };

  const handleHeroTouchMove = (e: React.TouchEvent) => {
    if (
      heroTouchStartXRef.current === null ||
      heroTouchStartYRef.current === null ||
      e.touches.length !== 1
    ) {
      return;
    }
    const dx = e.touches[0].clientX - heroTouchStartXRef.current;
    const dy = e.touches[0].clientY - heroTouchStartYRef.current;
    if (!heroSwipeLockedRef.current && Math.abs(dx) > 10 && Math.abs(dx) > Math.abs(dy)) {
      heroSwipeLockedRef.current = true;
    }
  };

  const handleHeroTouchEnd = (e: React.TouchEvent) => {
    const startX = heroTouchStartXRef.current;
    const startY = heroTouchStartYRef.current;
    heroTouchStartXRef.current = null;
    heroTouchStartYRef.current = null;
    const wasHorizontal = heroSwipeLockedRef.current;
    heroSwipeLockedRef.current = false;
    if (startX === null || startY === null || e.changedTouches.length === 0) return;
    const dx = e.changedTouches[0].clientX - startX;
    const dy = e.changedTouches[0].clientY - startY;
    if ((wasHorizontal || Math.abs(dx) > Math.abs(dy)) && Math.abs(dx) >= 42) {
      stepHero(dx < 0 ? 1 : -1);
    }
  };

  const handleTabKeyDown = (e: React.KeyboardEvent, idx: number) => {
    let nextIdx: number | null = null;
    if (e.key === "ArrowRight") nextIdx = (idx + 1) % OTT_TABS.length;
    else if (e.key === "ArrowLeft") nextIdx = (idx - 1 + OTT_TABS.length) % OTT_TABS.length;
    else if (e.key === "Home") nextIdx = 0;
    else if (e.key === "End") nextIdx = OTT_TABS.length - 1;
    if (nextIdx === null) return;
    e.preventDefault();
    setHeroIdx(0);
    onSelectOtt(OTT_TABS[nextIdx].id);
    tabRefs.current[nextIdx]?.focus();
  };

  const triggerRefresh = async () => {
    if (refreshing) return;
    setRefreshing(true);
    try {
      await onRefresh();
    } finally {
      setRefreshing(false);
      setPullOffset(0);
    }
  };

  const handleTouchStart = (e: React.TouchEvent) => {
    const target = e.target as HTMLElement | null;
    const insideHorizontalCarousel = Boolean(target?.closest(".overflow-x-auto, [data-hero-swipe]"));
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
      <header className="ios-header-bar shrink-0 border-b border-white/[0.065] pl-[calc(12px+env(safe-area-inset-left,0px))] pr-[calc(12px+env(safe-area-inset-right,0px))] sm:pl-[calc(16px+env(safe-area-inset-left,0px))] sm:pr-[calc(16px+env(safe-area-inset-right,0px))] pb-2.5 z-20">
        <div className="flex items-center justify-between gap-1.5 sm:gap-2 pt-2">
          {!isRegular && (
            <div className="hidden min-[390px]:flex items-center gap-2 shrink-0">
              <MirrorLogo className="h-6 w-6" />
              <span className="hidden sm:inline font-display text-[16px] font-semibold tracking-tight">
                Mirror
              </span>
            </div>
          )}

          <div
            role="tablist"
            aria-label="Streaming platform"
            className="flex items-center bg-[#111115] border border-white/[0.075] rounded-xl p-1 gap-0.5 flex-1 min-w-0 max-w-[360px] overflow-x-auto no-scrollbar"
          >
            {OTT_TABS.map((tab, idx) => {
              const active = ott === tab.id;
              return (
                <button
                  key={tab.id}
                  ref={(el) => {
                    tabRefs.current[idx] = el;
                  }}
                  type="button"
                  role="tab"
                  aria-selected={active}
                  tabIndex={active ? 0 : -1}
                  onKeyDown={(e) => handleTabKeyDown(e, idx)}
                  onClick={() => {
                    setHeroIdx(0);
                    onSelectOtt(tab.id);
                  }}
                  className={`btn-press flex-1 min-h-[44px] px-1.5 sm:px-2 rounded-lg text-[12px] sm:text-[13px] font-medium whitespace-nowrap cursor-pointer ${FOCUS_RING} ${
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
            className={`btn-press shrink-0 min-h-[44px] min-w-[44px] rounded-xl bg-white/[0.05] text-[#d4d4dc] flex items-center justify-center cursor-pointer disabled:opacity-50 ${FOCUS_RING}`}
          >
            <RefreshCw
              className={`h-4 w-4 ${refreshing ? "animate-spin" : ""}`}
              aria-hidden="true"
            />
          </button>
          {profiles && (
            <button
              type="button"
              onClick={profiles.openSwitcher}
              aria-label={`Switch profile, ${profiles.current.name} is watching`}
              className={`btn-press shrink-0 h-11 w-11 flex items-center justify-center rounded-xl cursor-pointer ${FOCUS_RING}`}
            >
              <Avatar avatarId={profiles.current.avatarId} name={profiles.current.name} className="h-8 w-8 rounded-[10px] text-[12px]" />
            </button>
          )}
        </div>
      </header>

      <div
        ref={scrollRef}
        onTouchStart={handleTouchStart}
        onTouchMove={handleTouchMove}
        onTouchEnd={handleTouchEnd}
        onTouchCancel={handleTouchCancel}
        className="flex-1 overflow-y-auto scroll-touch relative"
      >
        {(pullOffset > 6 || refreshing) && (
          <div
            role={refreshing ? "status" : undefined}
            aria-live={refreshing ? "polite" : undefined}
            className="pointer-events-none sticky top-0 z-20 flex justify-center -mb-10 h-10 items-center"
            style={{
              transform: `translate3d(0, ${refreshing ? 8 : Math.max(-24, pullOffset - 32)}px, 0)`,
              opacity: refreshing ? 1 : Math.min(1, pullOffset / 44),
              transition: pullOffset === 0 || refreshing ? "transform 180ms var(--ease-out), opacity 160ms ease-out" : "none",
            }}
          >
            <div className="inline-flex items-center gap-2 rounded-full bg-[#17171d]/95 border border-white/[0.12] px-3.5 py-1.5 text-[12px] text-[#d4d4dc] shadow-lg">
              <Loader2
                className={`h-3.5 w-3.5 ${refreshing ? "animate-spin" : ""}`}
                aria-hidden="true"
              />
              <span>
                {refreshing
                  ? "Refreshing…"
                  : pullOffset >= 52
                    ? "Release to refresh"
                    : "Pull to refresh"}
              </span>
            </div>
          </div>
        )}

        {!isOnline && (
          <div
            role="status"
            className="ml-[calc(16px+env(safe-area-inset-left,0px))] mr-[calc(16px+env(safe-area-inset-right,0px))] sm:ml-[calc(24px+env(safe-area-inset-left,0px))] sm:mr-[calc(24px+env(safe-area-inset-right,0px))] mt-3 rounded-xl bg-[#e5a93b]/12 border border-[#e5a93b]/30 px-3.5 py-3 flex flex-wrap items-center justify-between gap-3"
          >
            <div className="flex items-center gap-2.5 min-w-0">
              <WifiOff className="h-4 w-4 text-[#e5a93b] shrink-0" aria-hidden="true" />
              <span className="text-[13px] font-medium text-[#f4f4f6]">
                You’re offline. Your downloads still work.
              </span>
            </div>
            {onOpenDownloads && (
              <button
                type="button"
                onClick={onOpenDownloads}
                className={`btn-press shrink-0 min-h-[40px] px-3.5 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[12.5px] font-semibold cursor-pointer ${FOCUS_RING}`}
              >
                Open Downloads
              </button>
            )}
          </div>
        )}

        {error && home && friendlyHomeError && isOnline && (
          <div
            role="alert"
            className="ml-[calc(16px+env(safe-area-inset-left,0px))] mr-[calc(16px+env(safe-area-inset-right,0px))] sm:ml-[calc(24px+env(safe-area-inset-left,0px))] sm:mr-[calc(24px+env(safe-area-inset-right,0px))] mt-3 rounded-xl bg-rose-500/10 border border-rose-400/25 px-3.5 py-2.5 flex items-center justify-between gap-3"
          >
            <span className="text-[12.5px] text-rose-200 line-clamp-2 min-w-0">
              {friendlyHomeError.summary}
            </span>
            <button
              type="button"
              disabled={refreshing}
              onClick={() => void triggerRefresh()}
              className={`btn-press shrink-0 min-h-[44px] px-3.5 rounded-lg bg-white/[0.1] text-[12.5px] font-semibold text-[#f4f4f6] cursor-pointer disabled:opacity-50 ${FOCUS_RING}`}
            >
              Retry
            </button>
          </div>
        )}

        {activeSlide && (
          <section
            data-hero-swipe
            onTouchStart={handleHeroTouchStart}
            onTouchMove={handleHeroTouchMove}
            onTouchEnd={handleHeroTouchEnd}
            onTouchCancel={handleHeroTouchEnd}
            className="relative h-[min(360px,58dvh)] w-full overflow-hidden bg-[#0c0c10]"
          >
            {isAnimeOtt(activeSlide.ott) ? (
              <AnimeArtwork
                proxyBaseUrl={proxyBaseUrl}
                wide={activeSlide.img}
                poster={animePosters.get(activeSlide.id) || ""}
                eager
              />
            ) : activeSlide.img && failedHeroImgKey !== activeSlideKey ? (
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

            <div className="absolute inset-x-0 bottom-0 pl-[calc(16px+env(safe-area-inset-left,0px))] sm:pl-[calc(24px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] sm:pr-[calc(24px+env(safe-area-inset-right,0px))] py-3 sm:py-5 flex flex-col gap-2 sm:gap-2.5">
              {activeSlide.rating && (
                <div className="text-[12px] text-[#d4d4dc] tabular-nums">
                  {activeSlide.rating}
                </div>
              )}

              {activeSlide.logo && failedHeroLogoKey !== activeSlideKey ? (
                <img
                  key={`logo-${activeSlideKey}`}
                  src={proxyImg(proxyBaseUrl, activeSlide.logo)}
                  alt={activeSlide.title?.trim() || `${activeSlideOttLabel} featured spotlight`}
                  onError={() => setFailedHeroLogoKey(activeSlideKey)}
                  className="max-h-10 sm:max-h-14 max-w-[240px] sm:max-w-[260px] object-contain object-left"
                />
              ) : (
                <h1 className="font-display text-[20px] sm:text-[26px] font-semibold tracking-tight text-[#f4f4f6] line-clamp-2 leading-tight">
                  {activeSlide.title?.trim() || `${activeSlideOttLabel} Spotlight`}
                </h1>
              )}

              {activeSlide.desc && (
                <p className="text-[12.5px] sm:text-[13px] leading-[1.45] text-[#c8c8d2] line-clamp-1 sm:line-clamp-2 max-w-[54ch]">
                  {activeSlide.desc}
                </p>
              )}

              <div className="flex flex-wrap items-center gap-2 pt-0.5">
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
                  className={`btn-press min-h-[44px] px-4 sm:px-5 rounded-xl bg-[#f4f4f6] text-[#08080a] font-semibold text-[14px] flex items-center gap-2 cursor-pointer disabled:opacity-60 ${FOCUS_RING}`}
                >
                  {isStartingActiveHero ? (
                    <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
                  ) : (
                    <Play className="h-4 w-4 fill-current" aria-hidden="true" />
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
                  className={`btn-press min-h-[44px] min-w-[44px] rounded-xl border flex items-center justify-center cursor-pointer disabled:opacity-60 ${FOCUS_RING} ${
                    isActiveSlideBookmarked
                      ? "bg-[#202028] border-white/[0.24] text-[#f4f4f6]"
                      : "bg-[#14141a]/90 border-white/[0.12] text-[#f4f4f6]"
                  }`}
                >
                  <Bookmark
                    className={`h-4.5 w-4.5 ${isActiveSlideBookmarked ? "fill-current" : ""}`}
                    aria-hidden="true"
                  />
                </button>
                <button
                  type="button"
                  onClick={() => onOpenTitle(activeSlide.ott, activeSlide.id)}
                  className={`btn-press min-h-[44px] px-3.5 sm:px-4 rounded-xl bg-[#14141a]/90 border border-white/[0.12] text-[#f4f4f6] font-medium text-[14px] flex items-center gap-2 cursor-pointer ${FOCUS_RING}`}
                >
                  <Info className="h-4 w-4" aria-hidden="true" />
                  <span>Details</span>
                </button>

                {slides.length > 1 && (
                  <div className="ml-auto flex items-center gap-1.5">
                    <button
                      type="button"
                      onClick={() => stepHero(-1)}
                      aria-label={`Previous spotlight, ${activeIdx + 1} of ${slides.length}`}
                      className={`btn-press hidden sm:flex min-h-[40px] min-w-[40px] rounded-xl bg-[#111115]/85 border border-white/[0.1] text-[#e4e4ec] items-center justify-center cursor-pointer ${FOCUS_RING}`}
                    >
                      <ChevronLeft className="h-4.5 w-4.5" aria-hidden="true" />
                    </button>
                    <button
                      type="button"
                      onClick={() => stepHero(1)}
                      aria-label={`Next spotlight, ${activeIdx + 1} of ${slides.length}`}
                      className={`btn-press hidden sm:flex min-h-[40px] min-w-[40px] rounded-xl bg-[#111115]/85 border border-white/[0.1] text-[#e4e4ec] items-center justify-center cursor-pointer ${FOCUS_RING}`}
                    >
                      <ChevronRight className="h-4.5 w-4.5" aria-hidden="true" />
                    </button>
                  </div>
                )}
              </div>

              {slides.length > 1 && (
                <div
                  className="flex items-center justify-center sm:justify-start gap-1.5 pt-0.5"
                  role="group"
                  aria-label="Spotlight slides"
                >
                  {slides.map((s, idx) => {
                    const current = idx === activeIdx;
                    return (
                      <button
                        key={`${s.ott}:${s.id}-${idx}`}
                        type="button"
                        aria-label={`Show spotlight ${idx + 1} of ${slides.length}`}
                        aria-pressed={current}
                        onClick={() => setHeroIdx(idx)}
                        className={`p-1 -m-0.5 cursor-pointer rounded-full ${FOCUS_RING}`}
                      >
                        <span
                          aria-hidden="true"
                          className={`block h-1.5 rounded-full transition-[transform,opacity,background-color] duration-200 ${
                            current
                              ? "w-4 bg-[#f4f4f6] opacity-100"
                              : "w-1.5 bg-white/45 opacity-75"
                          }`}
                        />
                      </button>
                    );
                  })}
                </div>
              )}
            </div>
          </section>
        )}

        <div className="pl-[calc(16px+env(safe-area-inset-left,0px))] sm:pl-[calc(24px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] sm:pr-[calc(24px+env(safe-area-inset-right,0px))] py-5 space-y-7 pb-10">
          {showCommunityCard && (
            <section
              aria-label="Mirror community"
              className="rounded-xl bg-[#111115] border border-white/[0.08] p-4 flex flex-wrap items-center justify-between gap-3"
            >
              <div className="flex items-center gap-3 min-w-0 flex-1">
                <div className="h-9 w-9 rounded-xl bg-[#17171d] border border-white/[0.08] text-[#f4f4f6] flex items-center justify-center shrink-0">
                  <DiscordMark className="h-4.5 w-4.5" />
                </div>
                <div className="min-w-0">
                  <div className="text-[14px] font-semibold text-[#f4f4f6]">
                    Enjoying Mirror?
                  </div>
                  <p className="text-[12.5px] text-[#9b9ba8] leading-snug">
                    Join Discord or Telegram for updates and support.
                  </p>
                </div>
              </div>
              <div className="flex items-center gap-1.5 shrink-0">
                <button
                  type="button"
                  onClick={() => {
                    if (discordInviteAvailable && onJoinDiscord) {
                      onJoinDiscord();
                    } else if (onOpenCommunity) {
                      onOpenCommunity();
                    }
                  }}
                  className={`btn-press min-h-[40px] px-3.5 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13px] font-semibold inline-flex items-center gap-1.5 cursor-pointer ${FOCUS_RING}`}
                >
                  <span>Join</span>
                  <ExternalLink className="h-3.5 w-3.5" aria-hidden="true" />
                </button>
                {onDismissCommunityCard && (
                  <button
                    type="button"
                    onClick={onDismissCommunityCard}
                    aria-label="Dismiss community card"
                    className={`btn-press min-h-[40px] min-w-[40px] rounded-xl text-[#9b9ba8] flex items-center justify-center cursor-pointer ${FOCUS_RING}`}
                  >
                    <X className="h-4 w-4" aria-hidden="true" />
                  </button>
                )}
              </div>
            </section>
          )}

          {continueWatching.length > 0 && (
            <section className="space-y-3">
              <div className="flex items-baseline justify-between">
                <h2 className="font-display text-[17px] font-semibold text-[#f4f4f6]">
                  Continue Watching
                </h2>
                <span className="tabular-nums text-[12px] text-[#838391]">
                  {continueWatching.length}
                </span>
              </div>
              <div className="flex gap-3 overflow-x-auto no-scrollbar pb-1">
                {continueWatching.map((item) => {
                  const itemKey = `${item.ott}-${item.titleId}`;
                  const isUpNext = hasUpNextEpisode(item);
                  const { positionMs, durationMs } = resolveWatchProgressMs(item);
                  const ratio =
                    !isUpNext && durationMs > 0
                      ? Math.min(1, Math.max(0, positionMs / durationMs))
                      : 0;
                  const animeAudio = isAnimeOtt(item.ott)
                    ? getAnimeAudioFromIds(
                        isUpNext ? item.nextContentId || item.contentId : item.contentId,
                        isUpNext ? item.nextSeasonId || item.seasonId : item.seasonId,
                      )
                    : null;
                  const animeAudioTag = animeAudio ? ` · ${getAnimeAudioLabel(animeAudio, true)}` : "";
                  const remainingText = formatRemainingLabel(positionMs, durationMs);
                  const subtitle = isUpNext
                    ? `Up next · ${formatUpNextEpLabel(item)}${animeAudioTag}`
                    : item.epLabel
                      ? `${item.epLabel}${animeAudioTag} · ${remainingText}`
                      : `${remainingText}${animeAudioTag}`;
                  const imgSrc =
                    isUpNext && item.nextStillUrl
                      ? item.nextStillUrl
                      : item.backdrop || item.poster;
                  const topCrop = isPortraitPosterUrl(imgSrc);
                  const menuOpen = openCwMenuKey === itemKey;

                  return (
                    <div
                      key={itemKey}
                      data-cw-menu
                      className="relative w-[240px] shrink-0 rounded-xl bg-[#111115] border border-white/[0.08]"
                    >
                      <div className="relative aspect-video bg-[#17171d] rounded-t-xl overflow-hidden">
                        <button
                          type="button"
                          aria-label={`${isUpNext ? "Play next episode of" : "Resume"} ${item.title}${subtitle ? `, ${subtitle}` : ""}`}
                          onClick={() => onPlayTarget(buildContinueWatchingTarget(item))}
                          className={`w-full h-full block cursor-pointer ${FOCUS_RING}`}
                        >
                          {isAnimeOtt(item.ott) ? (
                            <AnimeArtwork
                              proxyBaseUrl={proxyBaseUrl}
                              wide={topCrop || imgSrc === item.poster ? "" : imgSrc}
                              poster={animePosters.get(item.titleId) || item.poster || imgSrc}
                            />
                          ) : (
                            <MediaImage
                              proxyBaseUrl={proxyBaseUrl}
                              src={imgSrc}
                              alt=""
                              fallbackLabel={item.title}
                              className={topCrop ? "object-top" : undefined}
                            />
                          )}
                          <div className="absolute inset-0 bg-gradient-to-t from-black/75 via-transparent to-transparent" />
                          <span
                            aria-hidden="true"
                            className="absolute bottom-2.5 left-2.5 h-8 w-8 rounded-full bg-[#f4f4f6] text-[#08080a] flex items-center justify-center shadow"
                          >
                            <Play className="h-3.5 w-3.5 fill-current translate-x-[0.5px]" />
                          </span>
                          {isUpNext && (
                            <span className="absolute top-2 left-2 px-2 py-0.5 rounded-md text-[11px] font-semibold bg-[#e5a93b] text-[#08080a]">
                              Up next
                            </span>
                          )}
                          {ratio > 0 && (
                            <div
                              aria-hidden="true"
                              className="absolute bottom-0 inset-x-0 h-[3px] bg-white/20 overflow-hidden"
                            >
                              <div
                                className="h-full w-full bg-[#e5a93b] progress-bar-fill"
                                style={{ transform: `scaleX(${ratio})` }}
                              />
                            </div>
                          )}
                        </button>
                      </div>

                      <div className="flex items-center gap-1 pl-3 pr-1 py-1.5 min-h-[50px]">
                        <button
                          type="button"
                          aria-label={`Open details for ${item.title}`}
                          onClick={() => onOpenTitle(item.ott, item.titleId)}
                          className={`flex-1 min-w-0 text-left cursor-pointer rounded-lg py-0.5 ${FOCUS_RING}`}
                        >
                          <div className="text-[13.5px] font-medium text-[#f4f4f6] truncate">
                            {item.title}
                          </div>
                          <div className="text-[12px] tabular-nums text-[#9b9ba8] truncate">
                            {subtitle}
                          </div>
                        </button>
                        <button
                          type="button"
                          aria-label={`More options for ${item.title}`}
                          aria-expanded={menuOpen}
                          aria-haspopup="menu"
                          onClick={() => setOpenCwMenuKey((curr) => (curr === itemKey ? null : itemKey))}
                          className={`btn-press shrink-0 min-h-[40px] min-w-[40px] rounded-lg text-[#9b9ba8] flex items-center justify-center cursor-pointer ${FOCUS_RING}`}
                        >
                          <MoreHorizontal className="h-4.5 w-4.5" aria-hidden="true" />
                        </button>
                      </div>

                      {menuPresent && lastMenu.current === itemKey && (
                        <div
                          inert={!menuOpen}
                          data-closing={!menuOpen}
                          role="menu"
                          className="animate-popover surface-popover absolute right-2 bottom-12 z-30 w-[212px] rounded-xl p-1.5 space-y-0.5 origin-bottom-right"
                        >
                          <button
                            type="button"
                            role="menuitem"
                            onClick={() => {
                              setOpenCwMenuKey(null);
                              onOpenTitle(item.ott, item.titleId);
                            }}
                            className={`btn-press w-full min-h-[42px] px-3 rounded-lg text-left text-[13px] text-[#f4f4f6] flex items-center gap-2.5 cursor-pointer hover:bg-white/[0.06] ${FOCUS_RING}`}
                          >
                            <Info className="h-4 w-4 text-[#9b9ba8] shrink-0" aria-hidden="true" />
                            <span>Open details</span>
                          </button>
                          <button
                            type="button"
                            role="menuitem"
                            onClick={() => {
                              setOpenCwMenuKey(null);
                              onRemoveContinueWatching(item.ott, item.titleId);
                            }}
                            className={`btn-press w-full min-h-[42px] px-3 rounded-lg text-left text-[13px] text-rose-300 flex items-center gap-2.5 cursor-pointer hover:bg-white/[0.06] ${FOCUS_RING}`}
                          >
                            <Trash2 className="h-4 w-4 shrink-0" aria-hidden="true" />
                            <span>Remove from row</span>
                          </button>
                        </div>
                      )}
                    </div>
                  );
                })}
              </div>
            </section>
          )}

          {watchlist.length > 0 && (
            <section className="space-y-3">
              <div className="flex items-center justify-between gap-2">
                <div className="flex items-center gap-2">
                  <Bookmark className="h-4 w-4 text-[#f4f4f6]" aria-hidden="true" />
                  <h2 className="font-display text-[17px] font-semibold text-[#f4f4f6]">
                    Watchlist
                  </h2>
                  <span className="tabular-nums text-[12px] text-[#838391]">
                    {watchlist.length}
                  </span>
                </div>
                {onOpenWatchlist && (
                  <button
                    type="button"
                    onClick={onOpenWatchlist}
                    className={`btn-press min-h-[36px] px-2.5 rounded-lg text-[13px] font-medium text-[#9b9ba8] cursor-pointer ${FOCUS_RING}`}
                  >
                    See all
                  </button>
                )}
              </div>
              <div className="flex gap-3 overflow-x-auto no-scrollbar pb-1">
                {watchlist.map((w) => (
                  <button
                    key={`${w.ott}-${w.titleId}`}
                    type="button"
                    onMouseEnter={() => onPrefetchTitle(w.ott, w.titleId)}
                    onClick={() => onOpenTitle(w.ott, w.titleId)}
                    className={`card-tile btn-press w-[216px] sm:w-[244px] shrink-0 text-left rounded-xl overflow-hidden bg-[#111115] border border-white/[0.08] cursor-pointer ${FOCUS_RING}`}
                  >
                    <div className="relative aspect-video bg-[#17171d]">
                      <MediaImage
                        proxyBaseUrl={proxyBaseUrl}
                        src={w.backdrop || w.poster}
                        alt=""
                        fallbackLabel={w.title}
                        className={isPortraitPosterUrl(w.backdrop || w.poster) ? "object-top" : undefined}
                      />
                    </div>
                    <div className="px-3 py-2 min-w-0">
                      <div className="text-[13px] font-medium text-[#f4f4f6] truncate">
                        {w.title}
                      </div>
                      {(w.year || w.kind) && (
                        <div className="text-[12px] tabular-nums text-[#838391] truncate">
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
                    vertical={usesPosterArt(item.ott) || isPortraitPosterUrl(item.poster)}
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
                          usesPosterArt(ott)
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

          {error && !home && friendlyHomeError && (
            <div
              role="alert"
              className="rounded-xl bg-[#111115] border border-white/[0.08] p-5 flex flex-col items-center text-center gap-3"
            >
              <div className="h-10 w-10 rounded-xl bg-rose-500/10 border border-rose-400/25 flex items-center justify-center text-rose-300">
                <AlertCircle className="h-5 w-5" aria-hidden="true" />
              </div>
              <div className="space-y-1 max-w-[38ch]">
                <h2 className="font-display text-[16px] font-semibold text-[#f4f4f6]">
                  Couldn’t load {activeOttLabel}
                </h2>
                <p className="text-[13px] text-[#9b9ba8] leading-relaxed">
                  {isOnline
                    ? friendlyHomeError.summary
                    : "You're offline. Open Downloads to watch saved titles."}
                </p>
                {friendlyHomeError.detail && (
                  <div className="pt-0.5">
                    <button
                      type="button"
                      onClick={() => setShowErrorDetails((v) => !v)}
                      className="text-[12px] text-[#9b9ba8] underline underline-offset-2 cursor-pointer"
                    >
                      {showErrorDetails ? "Hide details" : "Show details"}
                    </button>
                    {showErrorDetails && (
                      <p className="mt-1.5 rounded-lg bg-[#08080a] border border-white/[0.08] p-2.5 text-[11.5px] text-[#9b9ba8] break-words text-left">
                        {friendlyHomeError.detail}
                      </p>
                    )}
                  </div>
                )}
              </div>
              <div className="flex flex-wrap items-center justify-center gap-2">
                <button
                  type="button"
                  disabled={refreshing}
                  onClick={() => void triggerRefresh()}
                  className={`btn-press min-h-[44px] px-5 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13.5px] font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50 ${FOCUS_RING}`}
                >
                  <RefreshCw
                    className={`h-4 w-4 ${refreshing ? "animate-spin" : ""}`}
                    aria-hidden="true"
                  />
                  <span>Retry</span>
                </button>
                {!isOnline && onOpenDownloads && (
                  <button
                    type="button"
                    onClick={onOpenDownloads}
                    className={`btn-press min-h-[44px] px-4 rounded-xl bg-white/[0.08] border border-white/[0.1] text-[#f4f4f6] text-[13.5px] font-medium cursor-pointer ${FOCUS_RING}`}
                  >
                    Open Downloads
                  </button>
                )}
              </div>
            </div>
          )}

          {isCompletelyEmpty && (
            <div className="rounded-xl bg-[#111115] border border-white/[0.08] p-6 flex flex-col items-center text-center gap-3">
              <div className="space-y-1">
                <h2 className="font-display text-[16px] font-semibold text-[#f4f4f6]">
                  No {activeOttLabel} titles available
                </h2>
                <p className="text-[13px] text-[#838391]">
                  Try refreshing or pick another platform tab above.
                </p>
              </div>
              <button
                type="button"
                disabled={refreshing}
                onClick={() => void triggerRefresh()}
                className={`btn-press min-h-[44px] px-5 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13.5px] font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50 ${FOCUS_RING}`}
              >
                <RefreshCw
                  className={`h-4 w-4 ${refreshing ? "animate-spin" : ""}`}
                  aria-hidden="true"
                />
                <span>Refresh</span>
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
