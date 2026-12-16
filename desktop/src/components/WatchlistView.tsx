import { useState } from "react";
import { Bookmark, Play, Trash2 } from "lucide-react";
import { api } from "../api";
import type { Ott, WatchlistItem } from "../types";
import { MediaImage } from "./MediaImage";

const IS_MAC =
  typeof navigator !== "undefined" &&
  /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent);

interface WatchlistViewProps {
  items: WatchlistItem[];
  proxyBaseUrl: string;
  isMac?: boolean;
  isWindowFullscreen?: boolean;
  onOpenTitle: (ott: Ott, id: string) => void;
  onRemove: (item: WatchlistItem) => void;
  onGoDiscover: () => void;
}

export function WatchlistView({
  items,
  proxyBaseUrl,
  isMac = IS_MAC,
  isWindowFullscreen = false,
  onOpenTitle,
  onRemove,
  onGoDiscover,
}: WatchlistViewProps) {
  const [filter, setFilter] = useState<"all" | Ott>("all");

  const filtered =
    filter === "all" ? items : items.filter((i) => i.ott === filter);

  return (
    <div className="h-full overflow-y-auto">
      <div
        data-tauri-drag-region={isMac && !isWindowFullscreen ? true : undefined}
        className="sticky top-0 z-20 bg-[#08080a]/92 backdrop-blur-md border-b border-white/[0.065] px-6 sm:px-8 pt-6 pb-4 flex flex-wrap items-center justify-between gap-4"
      >
        <div className="flex items-baseline gap-2.5">
          <h1 className="font-display text-[22px] font-semibold text-[#f4f4f6]">
            Watchlist
          </h1>
          <span className="font-mono-num text-[12.5px] text-[#858593]">
            {filtered.length}
          </span>
        </div>

        <div className="inline-flex items-center p-1 rounded-lg bg-[#111115] border border-white/[0.07]">
          {(
            [
              ["all", "All"],
              ["nf", "Netflix"],
              ["pv", "Prime"],
              ["hs", "Hotstar"],
              ["anime", "Anime"],
            ] as const
          ).map(([id, label]) => (
            <button
              key={id}
              type="button"
              onClick={() => setFilter(id)}
              className={`btn-press h-7 px-3 rounded-md text-[12.5px] font-medium cursor-pointer ${
                filter === id
                  ? "bg-[#f4f4f6] text-[#08080a]"
                  : "text-[#8a8a98] hover:text-[#f4f4f6]"
              }`}
            >
              {label}
            </button>
          ))}
        </div>
      </div>

      <div className="px-6 sm:px-8 pt-6 pb-10">

      {filtered.length === 0 ? (
        <div className="py-24 flex flex-col items-center gap-3 text-center">
          <div className="h-11 w-11 rounded-xl bg-[#111115] border border-white/[0.07] flex items-center justify-center">
            <Bookmark className="h-4.5 w-4.5 text-[#858593]" />
          </div>
          <p className="text-[13.5px] text-[#8a8a98]">
            {items.length > 0 && filter !== "all"
              ? `No ${filter === "nf" ? "Netflix" : filter === "pv" ? "Prime Video" : filter === "hs" ? "Hotstar" : "Anime"} titles in your watchlist.`
              : "No saved titles yet."}
          </p>
          {items.length > 0 && filter !== "all" ? (
            <button
              type="button"
              onClick={() => setFilter("all")}
              className="btn-press h-9 px-4 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[13px] font-semibold cursor-pointer"
            >
              Show all
            </button>
          ) : (
            <button
              type="button"
              onClick={onGoDiscover}
              className="btn-press h-9 px-4 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[13px] font-semibold cursor-pointer"
            >
              Browse catalog
            </button>
          )}
        </div>
      ) : (
        <div
          className={`grid gap-3.5 ${
            filter === "anime"
              ? "grid-cols-2 sm:grid-cols-3 md:grid-cols-5 lg:grid-cols-6"
              : "grid-cols-2 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-5"
          }`}
        >
          {filtered.map((item) => (
            <div
              key={`${item.ott}:${item.titleId}`}
              className="card-tile relative rounded-xl overflow-hidden bg-[#111115] border border-white/[0.07]"
            >
              <button
                type="button"
                onMouseEnter={() => api.prefetchTitle(item.ott, item.titleId)}
                onClick={() => onOpenTitle(item.ott, item.titleId)}
                className="block w-full text-left cursor-pointer"
              >
                <div
                  className={`relative ${
                    filter === "anime" ? "aspect-[2/3]" : "aspect-video"
                  } overflow-hidden`}
                >
                  <MediaImage
                    proxyBaseUrl={proxyBaseUrl}
                    src={item.ott === "anime" && filter !== "anime" ? item.backdrop || item.poster : item.poster || item.backdrop}
                    alt={item.title}
                    fallbackLabel={item.title}
                    className={item.ott === "anime" ? "object-top" : undefined}
                  />
                  <div className="card-overlay absolute inset-0 bg-black/30 flex items-end justify-end p-2.5">
                    <span className="card-overlay-pill h-7.5 w-7.5 rounded-full bg-[#f4f4f6] text-[#08080a] flex items-center justify-center">
                      <Play className="h-3 w-3 fill-current translate-x-[0.5px]" />
                    </span>
                  </div>
                </div>
                <div className="px-3 py-2.5">
                  <p className="text-[13px] font-medium text-[#f4f4f6] truncate">
                    {item.title}
                  </p>
                  <p className="text-[11px] font-mono-num text-[#858593]">
                    {item.year || item.kind}
                  </p>
                </div>
              </button>
              <button
                type="button"
                title="Remove from watchlist"
                aria-label={`Remove ${item.title} from watchlist`}
                onClick={() => onRemove(item)}
                className="card-overlay absolute top-2 right-2 h-7 w-7 rounded-md bg-[#08080a]/90 text-[#9b9ba8] hover:text-rose-300 flex items-center justify-center cursor-pointer"
              >
                <Trash2 className="h-3.5 w-3.5" />
              </button>
            </div>
          ))}
        </div>
      )}
      </div>
    </div>
  );
}
