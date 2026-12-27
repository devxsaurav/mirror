import { useCallback, useEffect, useRef, useState } from "react";
import { useLibraryStore, type Ott } from "@mirror/client";

/** Defer hiding a title until Undo expires or the viewer leaves. */
export function useContinueWatching() {
  const items = useLibraryStore((state) => state.continueWatching);
  const [pending, setPending] = useState<Set<string>>(new Set());
  const commits = useRef(new Set<() => Promise<void>>());
  const flush = useCallback(async () => {
    await Promise.all([...commits.current].map((commit) => commit()));
  }, []);
  useEffect(() => () => {
    // Unmounted timers must never inspect a later viewer's library.
    commits.current.clear();
  }, []);
  const remove = useCallback((ott: Ott, titleId: string, onError: () => void) => {
    const key = `${ott}:${titleId}`;
    const current = () => useLibraryStore.getState().continueWatching.find(
      (entry) => entry.ott === ott && entry.titleId === titleId,
    );
    const original = current();
    if (!original) return;
    setPending((prev) => new Set(prev).add(key));
    const reveal = () => setPending((prev) => {
      const next = new Set(prev);
      next.delete(key);
      return next;
    });
    const queue = commits.current;
    const commit = async () => {
      if (!queue.delete(commit)) return;
      clearTimeout(timer);
      const latest = current();
      try {
        if (latest?.contentId === original.contentId && latest.updatedAt === original.updatedAt) {
          await useLibraryStore.getState().removeContinueWatching(ott, titleId);
        }
      } catch {
        onError();
      } finally {
        reveal();
      }
    };
    const timer = setTimeout(commit, 5000);
    queue.add(commit);
    return () => {
      queue.delete(commit);
      clearTimeout(timer);
      reveal();
    };
  }, []);
  const visible = pending.size ? items.filter((item) => !pending.has(`${item.ott}:${item.titleId}`)) : items;
  return { visible, remove, flush };
}
