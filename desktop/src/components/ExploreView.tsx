import { useState, type MutableRefObject } from "react";
import { Download, RefreshCw, Search, WifiOff } from "lucide-react";
import { MovieExploreView, type ExploreViewState } from "@mirror/ui";
import { api } from "../api";
import type { Ott } from "../types";

const IS_MAC =
  typeof navigator !== "undefined" &&
  /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent);

const prefetchTitle = (o: Ott, id: string) => {
  void api.prefetchTitle(o, id);
};

interface ExploreViewProps {
  proxyBaseUrl: string;
  isOffline: boolean;
  checkingOnline: boolean;
  isMac?: boolean;
  isWindowFullscreen?: boolean;
  visible?: boolean;
  stateRef?: MutableRefObject<ExploreViewState | null>;
  refreshNonce?: number;
  onRetryOnline: () => void;
  onOpenDownloads: () => void;
  onOpenSearch: () => void;
  onOpenTitle: (ott: Ott, id: string) => void;
  onPreviewOpenChange?: (open: boolean) => void;
}

export function ExploreView({
  proxyBaseUrl,
  isOffline,
  checkingOnline,
  isMac = IS_MAC,
  isWindowFullscreen = false,
  visible = true,
  stateRef,
  refreshNonce = 0,
  onRetryOnline,
  onOpenDownloads,
  onOpenSearch,
  onOpenTitle,
  onPreviewOpenChange,
}: ExploreViewProps) {
  const [localRefreshNonce, setLocalRefreshNonce] = useState(0);

  return (
    <MovieExploreView
      proxyBaseUrl={proxyBaseUrl}
      loadMovies={api.getDiscoveryMovies}
      searchCatalog={api.searchCatalog}
      onOpenTitle={onOpenTitle}
      onPrefetchTitle={prefetchTitle}
      onPreviewOpenChange={onPreviewOpenChange}
      variant="desktop"
      visible={visible}
      stateRef={stateRef}
      refreshNonce={refreshNonce + localRefreshNonce}
      paused={isOffline}
      headerDragRegion={isMac && !isWindowFullscreen}
      headerContent={
        <div className="flex items-center justify-between gap-3 sm:gap-4">
          <div className="flex items-baseline gap-2.5 min-w-0">
            <h1 className="font-display text-[20px] sm:text-[22px] font-semibold tracking-tight text-[#f4f4f6]">
              Explore
            </h1>
            <span className="hidden sm:inline text-[12.5px] text-[#838391] truncate">
              Worldwide movies
            </span>
          </div>

          <div className="flex items-center gap-2 min-w-0">
            <button
              type="button"
              onClick={onOpenSearch}
              title={isMac ? "Search titles (⌘K)" : "Search titles (Ctrl+K)"}
              aria-label="Search movies and shows"
              className="search-field btn-press group h-9 min-w-0 w-44 sm:w-64 px-2.5 sm:px-3 rounded-lg flex items-center gap-2 text-left cursor-pointer"
            >
              <Search className="h-3.5 w-3.5 text-[#858593] group-hover:text-[#d4d4dc] transition-colors duration-150 shrink-0" />
              <span className="flex-1 min-w-0 text-[12.5px] text-[#858593] group-hover:text-[#c8c8d2] transition-colors duration-150 truncate">
                Search movies & shows…
              </span>
              <kbd className="hidden sm:inline-block px-1.5 py-0.5 rounded bg-white/[0.05] border border-white/[0.08] font-mono-num text-[10px] text-[#858593] shrink-0">
                {isMac ? "⌘K" : "Ctrl K"}
              </kbd>
            </button>

            <button
              type="button"
              disabled={isOffline}
              onClick={() => setLocalRefreshNonce((n) => n + 1)}
              aria-label="Refresh Explore"
              title="Refresh Explore"
              className="btn-press h-9 w-9 shrink-0 rounded-lg bg-white/[0.05] hover:bg-white/[0.11] text-[#d4d4dc] flex items-center justify-center cursor-pointer disabled:opacity-45"
            >
              <RefreshCw className="h-3.5 w-3.5" />
            </button>
          </div>
        </div>
      }
      topBanner={
        isOffline ? (
          <section className="p-6 rounded-xl bg-[#111115] border border-white/[0.08] flex flex-wrap items-center justify-between gap-5">
            <div className="flex items-center gap-3.5 min-w-0">
              <div className="h-10 w-10 rounded-xl bg-amber-500/12 border border-amber-500/25 flex items-center justify-center shrink-0">
                <WifiOff className="h-4.5 w-4.5 text-amber-300" />
              </div>
              <div className="min-w-0">
                <h2 className="font-display text-[17px] font-semibold text-[#f4f4f6]">
                  You&apos;re offline
                </h2>
                <p className="text-[13px] text-[#8a8a98]">
                  Connect to the internet to browse worldwide movies in Explore.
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
                onClick={onRetryOnline}
                className="btn-press h-9 px-3.5 rounded-lg bg-white/[0.07] hover:bg-white/[0.12] text-[13px] font-medium text-[#e4e4ec] inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
              >
                <RefreshCw
                  className={`h-3.5 w-3.5 ${checkingOnline ? "animate-spin" : ""}`}
                />
                <span>Retry</span>
              </button>
            </div>
          </section>
        ) : null
      }
    />
  );
}
