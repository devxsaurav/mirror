import { useCallback, useEffect, useRef, useState } from "react";
import { useLibraryStore, type Ott } from "@mirror/client";
import { onSessionFlush } from "./session";

const UNDO_MS = 5000;

/**
 * Like the shared hook, but a pending removal is committed before the profile changes, so it can
 * only ever apply to the viewer who asked for it.
 */
export function useContinueWatching() {
  const items = useLibraryStore((state) => state.continueWatching);
  const [pending, setPending] = useState<Set<string>>(new Set());
  const commits = useRef(new Map<string, () => Promise<void>>());

  useEffect(
    () =>
      onSessionFlush(async () => {
        await Promise.allSettled([...commits.current.values()].map((commit) => commit()));
      }),
    [],
  );

  const remove = useCallback((ott: Ott, titleId: string, onError: () => void) => {
    const key = `${ott}:${titleId}`;
    const current = () =>
      useLibraryStore
        .getState()
        .continueWatching.find((entry) => entry.ott === ott && entry.titleId === titleId);
    const original = current();
    if (!original) return;
    setPending((prev) => new Set(prev).add(key));
    const reveal = () =>
      setPending((prev) => {
        const next = new Set(prev);
        next.delete(key);
        return next;
      });
    const commit = async () => {
      clearTimeout(timer);
      if (!commits.current.delete(key)) return;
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
    const timer = setTimeout(() => void commit(), UNDO_MS);
    commits.current.set(key, commit);
    return () => {
      clearTimeout(timer);
      commits.current.delete(key);
      reveal();
    };
  }, []);

  const visible = pending.size
    ? items.filter((item) => !pending.has(`${item.ott}:${item.titleId}`))
    : items;
  return { visible, remove };
}
