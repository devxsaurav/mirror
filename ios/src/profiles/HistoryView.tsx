import { useCallback, useEffect, useState } from "react";
import { ArrowLeft, ChevronDown, History, Trash2 } from "lucide-react";
import { useLibraryStore, type Ott, type WatchProgress } from "@mirror/client";
import { MediaImage, OttBadge } from "@mirror/ui";
import { api } from "../api";
import { historyApi } from "./backend";
import { useProfiles } from "./context";

const PAGE = 40;

const watchedAt = (seconds: number) =>
  new Date(seconds * 1000).toLocaleString(undefined, {
    day: "numeric",
    month: "short",
    hour: "numeric",
    minute: "2-digit",
  });

const fraction = (entry: WatchProgress) =>
  entry.completed ? 1 : entry.durationSec > 0 ? Math.min(1, entry.positionSec / entry.durationSec) : 0;

const titleKey = (entry: WatchProgress) => `${entry.ott}:${entry.titleId}`;

interface HistoryViewProps {
  proxyBaseUrl: string;
  onBack: () => void;
  onOpenTitle: (ott: Ott, id: string) => void;
}

export function HistoryView({ proxyBaseUrl, onBack, onOpenTitle }: HistoryViewProps) {
  const profileName = useProfiles()?.current.name ?? "this profile";
  const syncVersion = useLibraryStore((s) => s.progressSyncVersion);
  const [items, setItems] = useState<WatchProgress[] | null>(null);
  const [limit, setLimit] = useState(PAGE);
  const [failed, setFailed] = useState(false);
  const [open, setOpen] = useState<{ key: string; episodes: WatchProgress[] } | null>(null);
  const [confirm, setConfirm] = useState<string | null>(null);

  const load = useCallback(async () => {
    try {
      setItems(await historyApi.list(limit, 0));
      setFailed(false);
    } catch {
      setFailed(true);
    }
  }, [limit]);

  useEffect(() => void load(), [load, syncVersion]);

  const toggle = async (entry: WatchProgress) => {
    const key = titleKey(entry);
    if (open?.key === key) return setOpen(null);
    const episodes = await historyApi.episodes(entry.ott, entry.titleId).catch(() => null);
    if (!episodes) return setFailed(true);
    setOpen({ key, episodes: Object.values(episodes).sort((a, b) => b.updatedAt - a.updatedAt) });
  };

  const change = async (work: () => Promise<void>) => {
    setConfirm(null);
    setOpen(null);
    try {
      await work();
      await useLibraryStore.getState().refreshLibrary(api);
      useLibraryStore.getState().bumpProgressSync();
      await load();
    } catch {
      setFailed(true);
    }
  };

  const confirmCard = (message: string, action: string, onConfirm: () => void) => (
    <div role="alertdialog" aria-label={message} className="animate-view p-3.5 space-y-2.5 border-t border-white/[0.06]">
      <p className="text-[13px] leading-relaxed text-[#d4d4dc]">{message}</p>
      <div className="flex gap-2">
        <button type="button" onClick={onConfirm} className="btn-press flex-1 min-h-[44px] rounded-xl bg-rose-500/20 border border-rose-400/40 text-rose-200 text-[13px] font-semibold">
          {action}
        </button>
        <button type="button" onClick={() => setConfirm(null)} className="btn-press flex-1 min-h-[44px] rounded-xl bg-white/[0.08] text-[13px]">
          Cancel
        </button>
      </div>
    </div>
  );

  return (
    <div className="h-full flex flex-col overflow-hidden bg-[#08080a]">
      <header className="ios-header-bar shrink-0 border-b border-white/[0.065] pl-[calc(12px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] pb-2.5 flex items-center gap-2">
        <button type="button" onClick={onBack} aria-label="Go back" className="btn-press min-h-[44px] min-w-[44px] rounded-xl flex items-center justify-center">
          <ArrowLeft className="h-5 w-5" aria-hidden="true" />
        </button>
        <h1 className="font-display text-[18px] font-semibold flex-1 truncate">History</h1>
        {Boolean(items?.length) && (
          <button type="button" onClick={() => setConfirm("all")} className="btn-press min-h-[44px] px-2 text-[13.5px] text-rose-300">
            Clear
          </button>
        )}
      </header>

      {confirm === "all" &&
        confirmCard(
          `Clear all history for ${profileName}? Resume positions and watched markers reset. Watchlist stays.`,
          "Clear history",
          () => void change(historyApi.clear),
        )}

      <div className="flex-1 overflow-y-auto scroll-touch pl-[calc(16px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] py-4 pb-12">
        <div className="mx-auto w-full max-w-[680px] space-y-2">
          {failed && (
            <div role="alert" className="flex items-center justify-between gap-3 text-[13px] text-rose-300">
              Couldn’t update History.
              <button type="button" onClick={() => void load()} className="min-h-[44px] px-3 underline">
                Retry
              </button>
            </div>
          )}
          {items === null && !failed && <div className="skeleton-shimmer h-20 rounded-xl" />}
          {items?.length === 0 && (
            <div className="flex flex-col items-center gap-2 py-16 text-center">
              <History className="h-7 w-7 text-[#838391]" aria-hidden="true" />
              <p className="text-[14px] text-[#9b9ba8]">Titles {profileName} watches appear here.</p>
            </div>
          )}
          {items?.map((entry) => {
            const key = titleKey(entry);
            const expanded = open?.key === key;
            return (
              <article key={key} className="rounded-xl overflow-hidden bg-[#111115] border border-white/[0.08]">
                <div className="flex items-center gap-1 p-2">
                  <button type="button" onClick={() => onOpenTitle(entry.ott, entry.titleId)} className="btn-press flex items-center gap-3 flex-1 min-w-0 text-left">
                    <span className="relative block w-24 aspect-video shrink-0 rounded-lg overflow-hidden bg-[#17171d]">
                      <MediaImage proxyBaseUrl={proxyBaseUrl} src={entry.backdrop || entry.poster} alt="" fallbackLabel={entry.title} />
                      <span className="absolute left-0 bottom-0 h-[3px] bg-[#e5a93b]" style={{ width: `${fraction(entry) * 100}%` }} />
                    </span>
                    <span className="min-w-0">
                      <span className="block text-[14px] font-medium line-clamp-2 leading-snug">{entry.title}</span>
                      <span className="flex items-center gap-1.5 mt-1 text-[12px] text-[#838391] tabular-nums">
                        <OttBadge ott={entry.ott} compact />
                        {watchedAt(entry.updatedAt)}
                      </span>
                    </span>
                  </button>
                  {entry.epLabel && (
                    <button type="button" aria-expanded={expanded} aria-label={`Episodes of ${entry.title}`} onClick={() => void toggle(entry)} className="btn-press h-11 w-9 shrink-0 flex items-center justify-center text-[#9b9ba8]">
                      <ChevronDown className={`h-4 w-4 transition-transform duration-200 ${expanded ? "rotate-180" : ""}`} aria-hidden="true" />
                    </button>
                  )}
                  <button type="button" aria-label={`Remove ${entry.title} from History`} onClick={() => setConfirm(key)} className="btn-press h-11 w-9 shrink-0 flex items-center justify-center text-[#838391]">
                    <Trash2 className="h-4 w-4" aria-hidden="true" />
                  </button>
                </div>
                {expanded && (
                  <ul className="animate-view border-t border-white/[0.06] divide-y divide-white/[0.05]">
                    {open.episodes.map((episode) => (
                      <li key={episode.contentId} className="px-3 py-2.5 flex items-center justify-between gap-3 text-[12.5px]">
                        <span className="min-w-0 truncate">
                          {[episode.epLabel, episode.epTitle].filter(Boolean).join(" · ")}
                        </span>
                        <span className="shrink-0 tabular-nums text-[#838391]">
                          {episode.completed ? "Watched" : `${Math.round(fraction(episode) * 100)}%`}
                        </span>
                      </li>
                    ))}
                  </ul>
                )}
                {confirm === key &&
                  confirmCard(
                    `Remove ${entry.title}? This also resets resume and watched markers for it. Watchlist stays.`,
                    "Remove",
                    () => void change(() => historyApi.remove(entry.ott, entry.titleId)),
                  )}
              </article>
            );
          })}
          {items && items.length >= limit && (
            <button type="button" onClick={() => setLimit((n) => n + PAGE)} className="btn-press w-full min-h-[44px] rounded-xl bg-white/[0.06] text-[13.5px]">
              Show more
            </button>
          )}
        </div>
      </div>
    </div>
  );
}
