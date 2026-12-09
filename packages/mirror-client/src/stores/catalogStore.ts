import { create } from "zustand";
import { getMirrorApi, type MirrorApi } from "../bridge.ts";
import type { DiscoverShelf, Home, Ott } from "../types.ts";

export interface DetailTarget {
  ott: Ott;
  id: string;
}

export interface CatalogState {
  ott: Ott;
  homes: Partial<Record<Ott, Home>>;
  loadingHome: boolean;
  homeError: string | null;
  detailTarget: DetailTarget | null;
  discoverShelves: DiscoverShelf[];
  discoverLoaded: boolean;

  setOtt: (ott: Ott) => void;
  openDetail: (ott: Ott, id: string) => void;
  closeDetail: () => void;
  loadHome: (targetOtt: Ott, forceRefresh?: boolean, api?: MirrorApi) => Promise<Home | null>;
  loadDiscoverShelves: (api?: MirrorApi) => Promise<DiscoverShelf[]>;
  clearHomes: () => void;
  reset: () => void;
}

const INITIAL_STATE = {
  ott: "nf" as Ott,
  homes: {} as Partial<Record<Ott, Home>>,
  loadingHome: false,
  homeError: null as string | null,
  detailTarget: null as DetailTarget | null,
  discoverShelves: [] as DiscoverShelf[],
  discoverLoaded: false,
};

export const useCatalogStore = create<CatalogState>((set, get) => ({
  ...INITIAL_STATE,

  setOtt: (ott) => set({ ott }),

  openDetail: (ott, id) => set({ detailTarget: { ott, id } }),

  closeDetail: () => set({ detailTarget: null }),

  loadHome: async (targetOtt, forceRefresh = false, apiOverride) => {
    const existing = get().homes[targetOtt];
    if (!forceRefresh && existing) {
      return existing;
    }
    const api = apiOverride ?? getMirrorApi();
    set({ loadingHome: true, homeError: null });
    try {
      const home = await api.getHome(targetOtt, forceRefresh);
      set((state) => ({
        homes: { ...state.homes, [targetOtt]: home },
        loadingHome: false,
        homeError: null,
      }));
      return home;
    } catch (e) {
      set({ loadingHome: false, homeError: String(e) });
      return null;
    }
  },

  loadDiscoverShelves: async (apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    try {
      const shelves = await api.getDiscoverShelves();
      set({ discoverShelves: shelves, discoverLoaded: true });
      return shelves;
    } catch {
      set({ discoverLoaded: true });
      return [];
    }
  },

  clearHomes: () => set({ homes: {}, discoverShelves: [], discoverLoaded: false }),

  reset: () => set({ ...INITIAL_STATE }),
}));
