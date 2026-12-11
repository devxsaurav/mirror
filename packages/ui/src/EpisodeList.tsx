import type { ReactNode } from "react";
import { Check, CheckCircle2, Circle, HardDrive, Loader2, Play } from "lucide-react";
import {
  isWatchProgressCompleted,
  resolveWatchProgressMs,
  type Episode,
  type Season,
  type WatchProgress,
} from "@mirror/client";
import { MediaImage } from "./MediaImage.tsx";
import { Select } from "./Select.tsx";

export interface EpisodeListProps {
  seasons: Season[];
  selectedSeasonId: string;
  onSelectSeason: (seasonId: string) => void;
  episodes: Episode[];
  loadingSeason: boolean;
  nextPage: number | null;
  onLoadMore?: () => void;
  proxyBaseUrl: string;
  fallbackBackdrop: string;
  progressMap: Record<string, WatchProgress>;
  offlineEpisodeIds?: Set<string>;
  onPlayEpisode: (episode: Episode, index: number) => void;
  onToggleWatched?: (episode: Episode, index: number) => void;
  headerActions?: ReactNode;
  renderEpisodeActions?: (episode: Episode, index: number) => ReactNode;
}

export function EpisodeList({
  seasons,
  selectedSeasonId,
  onSelectSeason,
  episodes,
  loadingSeason,
  nextPage,
  onLoadMore,
  proxyBaseUrl,
  fallbackBackdrop,
  progressMap,
  offlineEpisodeIds,
  onPlayEpisode,
  onToggleWatched,
  headerActions,
  renderEpisodeActions,
}: EpisodeListProps) {
  return (
    <section className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-4 border-b border-white/[0.065] pb-3">
        <div className="flex items-baseline gap-2.5">
          <h2 className="font-display text-[18px] font-semibold text-[#f4f4f6]">Episodes</h2>
          <span className="font-mono-num text-[12px] text-[#858593]">{episodes.length}</span>
        </div>

        <div className="flex items-center gap-2.5">
          {headerActions}

          {seasons.length > 5 ? (
            <Select
              ariaLabel="Select season"
              value={selectedSeasonId}
              onChange={onSelectSeason}
              minWidth={172}
              options={seasons.map((s) => ({
                value: s.id,
                label: s.label,
                hint: s.episodes > 0 ? `${s.episodes} eps` : undefined,
              }))}
            />
          ) : seasons.length > 0 ? (
            <div className="flex flex-wrap items-center gap-1.5">
              {seasons.map((s) => {
                const active = s.id === selectedSeasonId;
                return (
                  <button
                    key={s.id}
                    type="button"
                    onClick={() => onSelectSeason(s.id)}
                    className={`btn-press h-7.5 px-3 rounded-md text-[12.5px] font-medium cursor-pointer ${
                      active
                        ? "bg-[#f4f4f6] text-[#08080a]"
                        : "bg-[#111115] border border-white/[0.07] text-[#9b9ba8] hover:text-[#f4f4f6]"
                    }`}
                  >
                    {s.label}
                    {s.episodes > 0 ? ` · ${s.episodes}` : ""}
                  </button>
                );
              })}
            </div>
          ) : null}
        </div>
      </div>

      {loadingSeason && episodes.length === 0 ? (
        <div className="space-y-2.5">
          {[0, 1, 2, 3].map((i) => (
            <div key={i} className="h-24 rounded-xl bg-[#111115]" />
          ))}
        </div>
      ) : (
        <div className="divide-y divide-white/[0.06] rounded-xl bg-[#111115] border border-white/[0.07] overflow-hidden">
          {episodes.map((ep, idx) => {
            const epProg = progressMap[ep.id];
            const { positionMs, durationMs } = epProg
              ? resolveWatchProgressMs(epProg)
              : { positionMs: 0, durationMs: 0 };
            const pct =
              durationMs > 0
                ? Math.max(0, Math.min(100, (positionMs / durationMs) * 100))
                : 0;
            const isWatched = epProg ? isWatchProgressCompleted(epProg) : false;
            const isOffline = offlineEpisodeIds?.has(ep.id) ?? false;
            return (
              <div
                key={ep.id}
                className="card-tile flex items-center gap-4 p-3.5 hover:bg-white/[0.025] transition-colors"
              >
                <button
                  type="button"
                  onClick={() => onPlayEpisode(ep, idx)}
                  className="relative w-[176px] aspect-video shrink-0 rounded-lg overflow-hidden border border-white/[0.08] cursor-pointer"
                >
                  <MediaImage
                    proxyBaseUrl={proxyBaseUrl}
                    src={ep.still || fallbackBackdrop}
                    alt={ep.title}
                    fallbackLabel={`E${ep.num || idx + 1}`}
                  />
                  <div className="card-overlay absolute inset-0 bg-black/40 flex items-center justify-center">
                    <span className="card-overlay-pill h-9 w-9 rounded-full bg-[#f4f4f6] text-[#08080a] flex items-center justify-center">
                      <Play className="h-3.5 w-3.5 fill-current translate-x-[1px]" />
                    </span>
                  </div>
                  {pct > 0 && (
                    <div className="absolute bottom-0 inset-x-0 h-[2.5px] bg-white/20">
                      <div className="h-full bg-[#e5a93b]" style={{ width: `${pct}%` }} />
                    </div>
                  )}
                </button>

                <button
                  type="button"
                  onClick={() => onPlayEpisode(ep, idx)}
                  className="flex-1 min-w-0 text-left space-y-1 cursor-pointer"
                >
                  <div className="flex items-center gap-2">
                    <span className="font-mono-num text-[11.5px] text-[#9b9ba8]">
                      E{String(ep.num || idx + 1).padStart(2, "0")}
                    </span>
                    <span className="text-[14px] font-medium text-[#f4f4f6] truncate">
                      {ep.title || `Episode ${ep.num || idx + 1}`}
                    </span>
                    {isWatched && (
                      <span className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded text-[10.5px] bg-emerald-500/15 text-emerald-300 shrink-0">
                        <Check className="h-3 w-3" />
                        Watched
                      </span>
                    )}
                    {isOffline && (
                      <span className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded text-[10.5px] bg-white/[0.08] text-[#d4d4dc] shrink-0">
                        <HardDrive className="h-2.5 w-2.5" />
                        Downloaded
                      </span>
                    )}
                  </div>
                  {ep.desc && (
                    <p className="text-[12.5px] leading-relaxed text-[#8a8a98] line-clamp-2 max-w-[72ch]">
                      {ep.desc}
                    </p>
                  )}
                </button>

                <div className="flex items-center gap-1.5 shrink-0">
                  {ep.runtime && (
                    <span className="font-mono-num text-[11.5px] text-[#858593] mr-2">
                      {ep.runtime}
                    </span>
                  )}
                  {onToggleWatched && (
                    <button
                      type="button"
                      title={isWatched ? "Mark as unwatched" : "Mark as watched"}
                      aria-label={isWatched ? "Mark as unwatched" : "Mark as watched"}
                      onClick={() => onToggleWatched(ep, idx)}
                      className="btn-press h-8 w-8 rounded-lg hover:bg-white/[0.08] text-[#858593] hover:text-emerald-300 flex items-center justify-center cursor-pointer"
                    >
                      {isWatched ? (
                        <CheckCircle2 className="h-4 w-4 text-emerald-400" />
                      ) : (
                        <Circle className="h-4 w-4" />
                      )}
                    </button>
                  )}
                  {renderEpisodeActions?.(ep, idx)}
                </div>
              </div>
            );
          })}
        </div>
      )}

      {nextPage && onLoadMore && (
        <div className="flex justify-center pt-1">
          <button
            type="button"
            disabled={loadingSeason}
            onClick={onLoadMore}
            className="btn-press h-9 px-4 rounded-lg bg-[#111115] hover:bg-[#1a1a22] border border-white/[0.08] text-[12.5px] font-medium text-[#d4d4dc] inline-flex items-center gap-2 cursor-pointer disabled:opacity-50"
          >
            {loadingSeason && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
            <span>Load more episodes</span>
          </button>
        </div>
      )}
    </section>
  );
}
