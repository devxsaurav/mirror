import { useCallback, useEffect, useState } from "react";
import { ChevronDown, History, Play, Trash2 } from "lucide-react";
import {
  buildContinueWatchingTarget,
  isWatchProgressCompleted,
  resolveWatchProgressMs,
  useLibraryStore,
} from "@mirror/client";
import { MediaImage } from "@mirror/ui";
import { profileApi } from "../profiles/commands";
import { useViewer } from "../profiles/context";
import { dangerButton, primaryButton, quietButton } from "../profiles/ui";
import type { ActivePlaybackTarget, Ott, WatchProgress } from "../types";

const PAGE = 40;
const keyOf = (item: WatchProgress) => `${item.ott}:${item.titleId}`;

function watchedOn(updatedAt: number) {
  if (!updatedAt) return "";
  const date = new Date(updatedAt < 1e12 ? updatedAt * 1000 : updatedAt);
  return date.toLocaleDateString(undefined, {
    day: "numeric",
    month: "short",
    year: date.getFullYear() === new Date().getFullYear() ? undefined : "numeric",
  });
}

function Progress({ item }: { item: WatchProgress }) {
  if (isWatchProgressCompleted(item)) {
    return <span className="text-[12px] text-[var(--ink-muted)]">Watched</span>;
  }
  const { positionMs, durationMs } = resolveWatchProgressMs(item);
  const percent = durationMs > 0 ? Math.min(100, Math.round((positionMs / durationMs) * 100)) : 0;
  return (
    <span
      role="img"
      aria-label={`${percent}% watched`}
      className="block h-[3px] w-24 overflow-hidden rounded-full bg-white/[0.1]"
    >
      <span className="block h-full bg-[var(--accent)]" style={{ width: `${percent}%` }} />
    </span>
  );
}

export function HistoryView({
  proxyBaseUrl,
  isMac,
  isWindowFullscreen,
  onPlay,
  onOpenTitle,
  onToast,
  onGoDiscover,
}: {
  proxyBaseUrl: string;
  isMac: boolean;
  isWindowFullscreen: boolean;
  onPlay: (target: ActivePlaybackTarget) => void;
  onOpenTitle: (ott: Ott, id: string) => void;
  onToast: (message: string) => void;
  onGoDiscover: () => void;
}) {
  const name = useViewer().active?.name ?? "this profile";
  const syncVersion = useLibraryStore((s) => s.progressSyncVersion);
  const [items, setItems] = useState<WatchProgress[] | null>(null);
  const [more, setMore] = useState(false);
  const [limit, setLimit] = useState(PAGE);
  const [failed, setFailed] = useState(false);
  const [open, setOpen] = useState<{ key: string; episodes: WatchProgress[] } | null>(null);
  const [removing, setRemoving] = useState<string | null>(null);
  const [clearing, setClearing] = useState(false);

  const load = useCallback(async () => {
    try {
      const rows = await profileApi.history(limit + 1, 0);
      setItems(rows.slice(0, limit));
      setMore(rows.length > limit);
      setFailed(false);
    } catch {
      setFailed(true);
    }
  }, [limit]);

  useEffect(() => {
    void load();
  }, [load, syncVersion]);

  const changed = async () => {
    await useLibraryStore.getState().refreshLibrary();
    await load();
  };

  const remove = async (item: WatchProgress) => {
    try {
      await profileApi.removeFromHistory(item.ott, item.titleId);
      setRemoving(null);
      await changed();
    } catch {
      onToast("Couldn’t remove this title. Try again.");
    }
  };

  const clear = async () => {
    try {
      await profileApi.clearHistory();
      setClearing(false);
      await changed();
    } catch {
      onToast("Couldn’t clear history. Try again.");
    }
  };

  const toggle = async (item: WatchProgress) => {
    const key = keyOf(item);
    if (open?.key === key) return setOpen(null);
    try {
      const progress = await profileApi.titleProgress(item.ott, item.titleId);
      const episodes = Object.values(progress).sort((a, b) =>
        a.epLabel.localeCompare(b.epLabel, undefined, { numeric: true }),
      );
      setOpen({ key, episodes });
    } catch {
      onToast("Couldn’t load episodes. Try again.");
    }
  };

  return (
    <div className="h-full overflow-y-auto">
      <div
        data-tauri-drag-region={isMac && !isWindowFullscreen ? true : undefined}
        className="surface-bar sticky top-0 z-20 flex flex-wrap items-center justify-between gap-4 border-b border-[var(--hairline)] bg-[var(--canvas)]/92 px-6 pt-6 pb-4 backdrop-blur-md sm:px-8"
      >
        <h1 className="font-display text-[22px] font-semibold">History</h1>
        {!!items?.length &&
          (clearing ? (
            <div
              role="alertdialog"
              aria-label="Clear history"
              className="flex flex-wrap items-center gap-2"
            >
              <span className="text-[13px] text-[var(--ink-secondary)]">
                Clear {name}’s history, resume points and watched marks? Watchlist stays.
              </span>
              <button type="button" autoFocus onClick={() => setClearing(false)} className={quietButton}>
                Keep
              </button>
              <button type="button" onClick={() => void clear()} className={dangerButton}>
                Clear history
              </button>
            </div>
          ) : (
            <button type="button" onClick={() => setClearing(true)} className={quietButton}>
              Clear history
            </button>
          ))}
      </div>

      <div className="mx-auto max-w-4xl px-6 pt-4 pb-10 sm:px-8">
        {failed && (
          <div role="alert" className="flex items-center gap-3 py-4 text-[13px] text-rose-200">
            Couldn’t load history.
            <button type="button" onClick={() => void load()} className={quietButton}>
              Retry
            </button>
          </div>
        )}
        {items?.length === 0 && (
          <div className="flex flex-col items-center gap-3 py-24 text-center">
            <History className="h-5 w-5 text-[var(--ink-muted)]" />
            <p className="text-[14px] text-[var(--ink-secondary)]">
              What {name} watches shows up here.
            </p>
            <button type="button" onClick={onGoDiscover} className={primaryButton}>
              Browse catalog
            </button>
          </div>
        )}
        <ul className="divide-y divide-[var(--hairline)]">
          {items?.map((item) => {
            const key = keyOf(item);
            const expanded = open?.key === key;
            return (
              <li key={key} className="py-3">
                <div className="flex items-center gap-4">
                  <button
                    type="button"
                    aria-label={`Open ${item.title}`}
                    onClick={() => onOpenTitle(item.ott, item.titleId)}
                    className="card-tile h-16 w-28 shrink-0 cursor-pointer overflow-hidden rounded-lg border border-[var(--hairline)]"
                  >
                    <MediaImage
                      proxyBaseUrl={proxyBaseUrl}
                      src={item.backdrop || item.poster}
                      fallbackLabel={item.title}
                    />
                  </button>
                  <div className="min-w-0 flex-1 space-y-1">
                    <p className="truncate text-[14px] font-medium">{item.title}</p>
                    <p className="truncate text-[12px] text-[var(--ink-muted)]">
                      {[item.epLabel, watchedOn(item.updatedAt)].filter(Boolean).join(", ")}
                    </p>
                    <Progress item={item} />
                  </div>
                  {item.epLabel && (
                    <button
                      type="button"
                      aria-expanded={expanded}
                      aria-label={`Episodes of ${item.title}`}
                      onClick={() => void toggle(item)}
                      className="btn-press flex h-8 w-8 cursor-pointer items-center justify-center rounded-lg text-[var(--ink-secondary)] hover:bg-white/[0.08]"
                    >
                      <ChevronDown
                        className={`h-4 w-4 transition-transform duration-200 ${expanded ? "rotate-180" : ""}`}
                      />
                    </button>
                  )}
                  <button
                    type="button"
                    aria-label={`Play ${item.title}`}
                    onClick={() => onPlay(buildContinueWatchingTarget(item))}
                    className="btn-press flex h-8 w-8 cursor-pointer items-center justify-center rounded-lg bg-white/[0.07] hover:bg-white/[0.14]"
                  >
                    <Play className="h-3.5 w-3.5 fill-current" />
                  </button>
                  <button
                    type="button"
                    aria-label={`Remove ${item.title} from history`}
                    onClick={() => setRemoving(removing === key ? null : key)}
                    className="btn-press flex h-8 w-8 cursor-pointer items-center justify-center rounded-lg text-[var(--ink-secondary)] hover:bg-rose-500/20 hover:text-rose-300"
                  >
                    <Trash2 className="h-3.5 w-3.5" />
                  </button>
                </div>
                {removing === key && (
                  <div
                    role="alertdialog"
                    aria-label={`Remove ${item.title} from history`}
                    className="profile-enter mt-3 flex flex-wrap items-center justify-end gap-2"
                  >
                    <p className="mr-auto text-[12px] text-[var(--ink-secondary)]">
                      This also resets your resume point and watched marks. Watchlist stays.
                    </p>
                    <button type="button" autoFocus onClick={() => setRemoving(null)} className={quietButton}>
                      Keep
                    </button>
                    <button type="button" onClick={() => void remove(item)} className={dangerButton}>
                      Remove
                    </button>
                  </div>
                )}
                {expanded && (
                  <ul className="profile-enter mt-3 space-y-1.5 pl-32">
                    {open.episodes.map((episode) => (
                      <li key={episode.contentId} className="flex items-center gap-3 text-[12px]">
                        <button
                          type="button"
                          onClick={() => onPlay(buildContinueWatchingTarget(episode))}
                          className="min-w-0 flex-1 cursor-pointer truncate py-0.5 text-left text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
                        >
                          {episode.epLabel} {episode.epTitle}
                        </button>
                        <Progress item={episode} />
                      </li>
                    ))}
                  </ul>
                )}
              </li>
            );
          })}
        </ul>
        {more && (
          <button type="button" onClick={() => setLimit((n) => n + PAGE)} className={`${quietButton} mt-4`}>
            Show more
          </button>
        )}
      </div>
    </div>
  );
}
