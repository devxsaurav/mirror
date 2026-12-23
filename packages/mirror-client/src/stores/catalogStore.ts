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
  detailStack: DetailTarget[];
  detailTarget: DetailTarget | null;
  discoverShelves: DiscoverShelf[];
  discoverLoaded: boolean;

  setOtt: (ott: Ott) => void;
  openDetail: (ott: Ott, id: string) => void;
  closeDetail: () => void;
  clearDetails: () => void;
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
  detailStack: [] as DetailTarget[],
  detailTarget: null as DetailTarget | null,
  discoverShelves: [] as DiscoverShelf[],
  discoverLoaded: false,
};

let homeRequestSeq = 0;
const latestHomeRequestByOtt: Partial<Record<Ott, number>> = {};

export const useCatalogStore = create<CatalogState>((set, get) => ({
  ...INITIAL_STATE,

  setOtt: (ott) => set({ ott }),

  openDetail: (ott, id) => set((state) => {
    if (state.detailTarget?.ott === ott && state.detailTarget.id === id) return state;
    const detailTarget = { ott, id };
    return { detailStack: [...state.detailStack, detailTarget], detailTarget };
  }),

  closeDetail: () => set((state) => {
    const detailStack = state.detailStack.slice(0, -1);
    return { detailStack, detailTarget: detailStack[detailStack.length - 1] ?? null };
  }),

  clearDetails: () => set({ detailStack: [], detailTarget: null }),

  loadHome: async (targetOtt, forceRefresh = false, apiOverride) => {
    const existing = get().homes[targetOtt];
    if (!forceRefresh && existing) {
      if (get().ott === targetOtt) {
        set({ loadingHome: false, homeError: null });
      }
      return existing;
    }
    const reqId = ++homeRequestSeq;
    latestHomeRequestByOtt[targetOtt] = reqId;
    const api = apiOverride ?? getMirrorApi();
    if (get().ott === targetOtt) {
      set({ loadingHome: true, homeError: null });
    }
    try {
      const home = await api.getHome(targetOtt, forceRefresh);
      const isLatestForOtt = latestHomeRequestByOtt[targetOtt] === reqId;
      set((state) => ({
        homes: isLatestForOtt ? { ...state.homes, [targetOtt]: home } : state.homes,
        ...(isLatestForOtt && state.ott === targetOtt
          ? { loadingHome: false, homeError: null }
          : {}),
      }));
      return home;
    } catch (e) {
      const isLatestForOtt = latestHomeRequestByOtt[targetOtt] === reqId;
      if (isLatestForOtt && get().ott === targetOtt) {
        set({ loadingHome: false, homeError: String(e) });
      }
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

  clearHomes: () => {
    homeRequestSeq += 1;
    delete latestHomeRequestByOtt.nf;
    delete latestHomeRequestByOtt.pv;
    delete latestHomeRequestByOtt.hs;
    delete latestHomeRequestByOtt.anime;
    set({ homes: {}, discoverShelves: [], discoverLoaded: false });
  },

  reset: () => {
    homeRequestSeq += 1;
    delete latestHomeRequestByOtt.nf;
    delete latestHomeRequestByOtt.pv;
    delete latestHomeRequestByOtt.hs;
    delete latestHomeRequestByOtt.anime;
    set({ ...INITIAL_STATE });
  },
}));
