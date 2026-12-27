import { memo, useRef } from "react";
import { ChevronLeft, ChevronRight } from "lucide-react";
import { usesPosterArt, type Ott, type Row } from "@mirror/client";
import { PosterCard } from "./PosterCard.tsx";

export interface MediaRowProps {
  row: Row;
  proxyBaseUrl: string;
  onOpenTitle: (ott: Ott, id: string) => void;
  onPrefetchTitle?: (ott: Ott, id: string) => void;
  /** Optional explicit override for portrait vs landscape cards. */
  vertical?: boolean;
}

const KNOWN_LANDSCAPE_POSTER_RE = /\/(?:poster|pv)\/341\/|\/(?:poster|hs|pv)\/h\/|\/pv\/c\//i;

export const MediaRow = memo(function MediaRow({
  row,
  proxyBaseUrl,
  onOpenTitle,
  onPrefetchTitle,
  vertical,
}: MediaRowProps) {
  const scrollerRef = useRef<HTMLDivElement | null>(null);
  const hasOnlyLandscapeUrls =
    row.items.length > 0 && row.items.every((item) => KNOWN_LANDSCAPE_POSTER_RE.test(item.poster));
  const isPosterRow = row.items.length > 0 && row.items.every((item) => usesPosterArt(item.ott));
  const isVertical = vertical ?? ((row.layout === "v" || isPosterRow) && !hasOnlyLandscapeUrls);

  const scrollBy = (dir: number) => {
    const el = scrollerRef.current;
    if (!el) return;
    el.scrollBy({ left: dir * el.clientWidth * 0.82, behavior: "smooth" });
  };

  return (
    <section
      className="space-y-3 group/rail"
      style={{
        contentVisibility: "auto",
        containIntrinsicSize: isVertical ? "auto 296px" : "auto 192px",
      }}
    >
      <div className="flex items-center justify-between gap-4">
        <h2 className="font-display text-[17px] font-semibold text-[#f4f4f6] truncate">
          {row.title}
        </h2>
        <div className="hidden [@media(hover:hover)_and_(pointer:fine)]:flex items-center gap-1 opacity-0 group-hover/rail:opacity-100 group-focus-within/rail:opacity-100 transition-opacity duration-150">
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

      <div ref={scrollerRef} className="flex gap-3 overflow-x-auto no-scrollbar pb-1">
        {row.items.map((item) => (
          <PosterCard
            key={`${item.ott}-${item.id}`}
            item={item}
            proxyBaseUrl={proxyBaseUrl}
            vertical={isVertical}
            onSelect={onOpenTitle}
            onPrefetch={onPrefetchTitle}
          />
        ))}
      </div>
    </section>
  );
});
