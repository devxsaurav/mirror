import { ArrowLeft, Bookmark, Trash2 } from "lucide-react";
import type { Ott, WatchlistItem } from "@mirror/client";
import { MediaImage, OttBadge } from "@mirror/ui";
import { isPortraitPosterUrl } from "../layout";

interface WatchlistViewProps {
  items: WatchlistItem[];
  proxyBaseUrl: string;
  columns: number;
  onBack: () => void;
  onOpenTitle: (ott: Ott, id: string) => void;
  onRemoveItem: (item: WatchlistItem) => void;
  onBrowseHome: () => void;
}

const FOCUS_RING =
  "focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60";

export function WatchlistView({
  items,
  proxyBaseUrl,
  columns,
  onBack,
  onOpenTitle,
  onRemoveItem,
  onBrowseHome,
}: WatchlistViewProps) {
  return (
    <div className="h-full flex flex-col overflow-hidden bg-[#08080a]">
      <header className="ios-header-bar shrink-0 border-b border-white/[0.065] pl-[calc(12px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] pb-2.5 flex items-center justify-between gap-2 z-20">
        <button
          type="button"
          onClick={onBack}
          aria-label="Go back"
          className={`btn-press min-h-[44px] min-w-[44px] rounded-xl text-[#f4f4f6] flex items-center justify-center cursor-pointer ${FOCUS_RING}`}
        >
          <ArrowLeft className="h-5 w-5" aria-hidden="true" />
        </button>

        <h1 className="font-display text-[18px] font-semibold text-[#f4f4f6] flex-1 truncate">
          Watchlist
        </h1>

        <span className="text-[13px] text-[#838391] tabular-nums shrink-0">
          {items.length}
        </span>
      </header>

      <div className="flex-1 overflow-y-auto scroll-touch pl-[calc(16px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] py-4 pb-10">
        {items.length === 0 ? (
          <div className="py-16 px-4 flex flex-col items-center text-center gap-3">
            <div className="h-12 w-12 rounded-2xl bg-[#111115] border border-white/[0.08] flex items-center justify-center text-[#9b9ba8]">
              <Bookmark className="h-5 w-5" aria-hidden="true" />
            </div>
            <div className="space-y-1 max-w-[30ch]">
              <p className="text-[14px] font-medium text-[#f4f4f6]">Your watchlist is empty</p>
              <p className="text-[13px] text-[#838391] leading-relaxed">
                Save movies, shows, or anime to find them here later.
              </p>
            </div>
            <button
              type="button"
              onClick={onBrowseHome}
              className={`btn-press mt-1 min-h-[44px] px-5 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13.5px] font-semibold cursor-pointer ${FOCUS_RING}`}
            >
              Browse Home
            </button>
          </div>
        ) : (
          <div
            className="grid gap-3"
            style={{ gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))` }}
          >
            {items.map((item) => {
              const src = item.backdrop || item.poster;
              const portrait = isPortraitPosterUrl(src);
              return (
                <div
                  key={`${item.ott}-${item.titleId}`}
                  className="flex flex-col rounded-xl overflow-hidden bg-[#111115] border border-white/[0.08]"
                >
                  <button
                    type="button"
                    onClick={() => onOpenTitle(item.ott, item.titleId)}
                    className={`btn-press flex-1 flex flex-col text-left cursor-pointer ${FOCUS_RING}`}
                  >
                    <div className="relative aspect-video w-full bg-[#17171d]">
                      <MediaImage
                        proxyBaseUrl={proxyBaseUrl}
                        src={src}
                        alt=""
                        fallbackLabel={item.title}
                        className={portrait ? "object-top" : undefined}
                      />
                      <span className="absolute top-1.5 left-1.5 pointer-events-none" aria-hidden="true">
                        <OttBadge ott={item.ott} compact />
                      </span>
                    </div>
                    <div className="px-2.5 pt-2 pb-1 min-w-0">
                      <div className="text-[13px] font-medium text-[#f4f4f6] line-clamp-2 leading-snug">
                        {item.title}
                      </div>
                      {(item.year || item.kind) && (
                        <div className="text-[12px] text-[#838391] tabular-nums truncate mt-0.5">
                          {item.year || item.kind}
                        </div>
                      )}
                    </div>
                  </button>
                  <div className="px-1.5 pb-1.5 flex justify-end">
                    <button
                      type="button"
                      onClick={() => onRemoveItem(item)}
                      aria-label={`Remove ${item.title} from Watchlist`}
                      className={`btn-press min-h-[36px] min-w-[36px] rounded-lg text-[#838391] hover:text-rose-300 flex items-center justify-center cursor-pointer ${FOCUS_RING}`}
                    >
                      <Trash2 className="h-3.5 w-3.5" aria-hidden="true" />
                    </button>
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </div>
    </div>
  );
}
