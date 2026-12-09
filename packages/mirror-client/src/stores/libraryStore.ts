import { create } from "zustand";
import { getMirrorApi, type MirrorApi } from "../bridge.ts";
import type { Ott, WatchlistItem, WatchProgress } from "../types.ts";

export interface LibraryState {
  continueWatching: WatchProgress[];
  watchlist: WatchlistItem[];
  progressSyncVersion: number;

  refreshLibrary: (api?: MirrorApi) => Promise<void>;
  removeContinueWatching: (ott: Ott, titleId: string, api?: MirrorApi) => Promise<void>;
  toggleWatchlist: (item: WatchlistItem, api?: MirrorApi) => Promise<boolean>;
  bumpProgressSync: () => void;
  reset: () => void;
}

const INITIAL_STATE = {
  continueWatching: [] as WatchProgress[],
  watchlist: [] as WatchlistItem[],
  progressSyncVersion: 0,
};

export const useLibraryStore = create<LibraryState>((set) => ({
  ...INITIAL_STATE,

  refreshLibrary: async (apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    try {
      const [cw, wl] = await Promise.all([
        api.getContinueWatching(),
        api.getWatchlist(),
      ]);
      set({ continueWatching: cw, watchlist: wl });
    } catch {
      // ignore transient errors; existing state stays visible
    }
  },

  removeContinueWatching: async (ott, titleId, apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    await api.removeContinueWatching(ott, titleId);
    set((state) => ({
      continueWatching: state.continueWatching.filter(
        (c) => !(c.ott === ott && c.titleId === titleId),
      ),
    }));
  },

  toggleWatchlist: async (item, apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    const added = await api.toggleWatchlist(item);
    const wl = await api.getWatchlist().catch(() => null);
    if (wl) {
      set({ watchlist: wl });
    }
    return added;
  },

  bumpProgressSync: () =>
    set((state) => ({ progressSyncVersion: state.progressSyncVersion + 1 })),

  reset: () => set({ ...INITIAL_STATE }),
}));
