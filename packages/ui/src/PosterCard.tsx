import { memo } from "react";
import { Play } from "lucide-react";
import { usesPosterArt, type Ott, type Poster } from "@mirror/client";
import { MediaImage } from "./MediaImage.tsx";

export interface PosterCardProps {
  item: Poster;
  proxyBaseUrl: string;
  vertical?: boolean;
  onSelect: (ott: Ott, id: string) => void;
  onPrefetch?: (ott: Ott, id: string) => void;
  className?: string;
  ariaLabel?: string;
}

export const PosterCard = memo(function PosterCard({
  item,
  proxyBaseUrl,
  vertical = false,
  onSelect,
  onPrefetch,
  className = "",
  ariaLabel,
}: PosterCardProps) {
  const label = ariaLabel ?? (item.title?.trim() || `${item.ott.toUpperCase()} title`);
  const showCaption = usesPosterArt(item.ott) && Boolean(item.title?.trim());

  return (
    <button
      type="button"
      aria-label={label}
      onMouseEnter={() => onPrefetch?.(item.ott, item.id)}
      onClick={() => onSelect(item.ott, item.id)}
      className={`card-tile btn-press relative shrink-0 rounded-xl overflow-hidden bg-[#111115] border border-white/[0.07] cursor-pointer ${
        vertical ? "w-[140px] sm:w-[164px] aspect-[2/3]" : "w-[216px] sm:w-[244px] aspect-[16/9]"
      } ${className}`}
    >
      <MediaImage
        proxyBaseUrl={proxyBaseUrl}
        src={item.poster}
        fallbackLabel={item.title}
        className={vertical ? "object-top" : undefined}
      />
      {showCaption && (
        <div className="pointer-events-none absolute inset-x-0 bottom-0 bg-gradient-to-t from-[#08080a]/95 via-[#08080a]/65 to-transparent px-2.5 pt-8 pb-2.5 text-left">
          <p className="text-[12px] font-medium leading-snug text-[#f4f4f6] line-clamp-2 drop-shadow-[0_1px_2px_rgba(0,0,0,0.9)]">
            {item.title}
          </p>
        </div>
      )}
      <div className="card-overlay absolute inset-0 bg-black/30 flex items-end justify-end p-2.5">
        <span className="card-overlay-pill h-8 w-8 rounded-full bg-[#f4f4f6] text-[#08080a] flex items-center justify-center">
          <Play className="h-3.5 w-3.5 fill-current translate-x-[1px]" />
        </span>
      </div>
    </button>
  );
});
