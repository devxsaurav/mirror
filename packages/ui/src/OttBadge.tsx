import type { Ott } from "@mirror/client";

const OTT_NAMES: Record<Ott, { name: string; short: string }> = {
  nf: { name: "Netflix", short: "NF" },
  pv: { name: "Prime Video", short: "PV" },
  hs: { name: "Hotstar", short: "HS" },
  anime: { name: "Anime", short: "ANI" },
  vega: { name: "VegaPlay", short: "VP" },
};

export interface OttBadgeProps {
  ott: Ott;
  compact?: boolean;
}

export function OttBadge({ ott, compact = false }: OttBadgeProps) {
  const meta = OTT_NAMES[ott] ?? OTT_NAMES.nf;
  const isAnime = ott === "anime";
  return (
    <span
      className={`inline-flex items-center rounded px-1.5 py-0.5 text-[10.5px] font-medium tracking-[0.02em] bg-[#08080a]/85 border ${
        isAnime
          ? "border-[#e5a93b]/35 text-[#f3ca74]"
          : "border-white/[0.1] text-[#d4d4dc]"
      }`}
    >
      {compact ? meta.short : meta.name}
    </span>
  );
}
