import { useState, type MutableRefObject } from "react";
import { RefreshCw, Search } from "lucide-react";
import type { Ott } from "@mirror/client";
import { MirrorLogo, MovieExploreView, type ExploreViewState } from "@mirror/ui";
import { api } from "../api";

interface ExploreViewProps {
  proxyBaseUrl: string;
  isRegular: boolean;
  visible?: boolean;
  stateRef?: MutableRefObject<ExploreViewState | null>;
  refreshNonce?: number;
  onOpenTitle: (ott: Ott, id: string) => void;
  onPrefetchTitle: (ott: Ott, id: string) => void;
  onOpenSearch: () => void;
}

export function ExploreView({
  proxyBaseUrl,
  isRegular,
  visible = true,
  stateRef,
  refreshNonce = 0,
  onOpenTitle,
  onPrefetchTitle,
  onOpenSearch,
}: ExploreViewProps) {
  const [localRefreshNonce, setLocalRefreshNonce] = useState(0);

  return (
    <MovieExploreView
      proxyBaseUrl={proxyBaseUrl}
      loadMovies={api.getDiscoveryMovies}
      searchCatalog={api.searchCatalog}
      onOpenTitle={onOpenTitle}
      onPrefetchTitle={onPrefetchTitle}
      variant="ios"
      visible={visible}
      stateRef={stateRef}
      refreshNonce={refreshNonce + localRefreshNonce}
      headerContent={
        <div className="flex items-center justify-between gap-2 pt-2">
          <div className="flex items-center gap-2 min-w-0">
            {!isRegular && <MirrorLogo className="h-6 w-6 shrink-0" />}
            <h1 className="font-display text-[20px] sm:text-[22px] font-semibold tracking-tight text-[#f4f4f6] truncate">
              Explore
            </h1>
          </div>

          <div className="flex items-center gap-1.5 shrink-0">
            <button
              type="button"
              onClick={onOpenSearch}
              aria-label="Search catalog"
              className="btn-press min-h-[44px] min-w-[44px] rounded-xl bg-white/[0.05] text-[#d4d4dc] flex items-center justify-center cursor-pointer focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60"
            >
              <Search className="h-4 w-4" aria-hidden="true" />
            </button>
            <button
              type="button"
              onClick={() => setLocalRefreshNonce((n) => n + 1)}
              aria-label="Refresh Explore"
              className="btn-press min-h-[44px] min-w-[44px] rounded-xl bg-white/[0.05] text-[#d4d4dc] flex items-center justify-center cursor-pointer focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60"
            >
              <RefreshCw className="h-4 w-4" aria-hidden="true" />
            </button>
          </div>
        </div>
      }
    />
  );
}
