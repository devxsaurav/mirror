import { useCallback, useState } from "react";
import { useLibraryStore, type Ott } from "@mirror/client";

/** Deleting a title clears every episode. Defer that write until the Undo period expires. */
export function useContinueWatching() {
  const items = useLibraryStore((state) => state.continueWatching);
  const [pending, setPending] = useState<Set<string>>(new Set());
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
    const timer = setTimeout(async () => {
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
    }, 5000);
    return () => {
      clearTimeout(timer);
      reveal();
    };
  }, []);
  const visible = pending.size ? items.filter((item) => !pending.has(`${item.ott}:${item.titleId}`)) : items;
  return { visible, remove };
}
