import { create } from "zustand";
import { getMirrorApi, type EnqueueDownloadRequest, type MirrorApi } from "../bridge.ts";
import type { DownloadRecord } from "../types.ts";

export interface DownloadsState {
  downloads: DownloadRecord[];

  loadDownloads: (api?: MirrorApi) => Promise<DownloadRecord[]>;
  upsertDownload: (record: DownloadRecord) => void;
  enqueueDownload: (req: EnqueueDownloadRequest, api?: MirrorApi) => Promise<DownloadRecord>;
  enqueueDownloadsBatch: (
    requests: EnqueueDownloadRequest[],
    api?: MirrorApi,
  ) => Promise<DownloadRecord[]>;
  pauseDownload: (id: string, api?: MirrorApi) => Promise<void>;
  resumeDownload: (id: string, api?: MirrorApi) => Promise<DownloadRecord>;
  cancelDownload: (id: string, api?: MirrorApi) => Promise<void>;
  deleteDownload: (id: string, deleteFile: boolean, api?: MirrorApi) => Promise<void>;
  reset: () => void;
}

export const useDownloadsStore = create<DownloadsState>((set) => ({
  downloads: [],

  loadDownloads: async (apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    const list = await api.listDownloads();
    set({ downloads: list });
    return list;
  },

  upsertDownload: (record) =>
    set((state) => {
      const idx = state.downloads.findIndex((d) => d.id === record.id);
      if (idx === -1) return { downloads: [record, ...state.downloads] };
      const copy = state.downloads.slice();
      copy[idx] = record;
      return { downloads: copy };
    }),

  enqueueDownload: async (req, apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    const rec = await api.enqueueDownload(req);
    set((state) => {
      const idx = state.downloads.findIndex((d) => d.id === rec.id);
      if (idx === -1) return { downloads: [rec, ...state.downloads] };
      const copy = state.downloads.slice();
      copy[idx] = rec;
      return { downloads: copy };
    });
    return rec;
  },

  enqueueDownloadsBatch: async (requests, apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    const records = await api.enqueueDownloadsBatch(requests);
    const refreshed = await api.listDownloads().catch(() => null);
    if (refreshed) {
      set({ downloads: refreshed });
    }
    return records;
  },

  pauseDownload: async (id, apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    await api.pauseDownload(id);
  },

  resumeDownload: async (id, apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    const rec = await api.resumeDownload(id);
    set((state) => {
      const idx = state.downloads.findIndex((d) => d.id === rec.id);
      if (idx === -1) return { downloads: [rec, ...state.downloads] };
      const copy = state.downloads.slice();
      copy[idx] = rec;
      return { downloads: copy };
    });
    return rec;
  },

  cancelDownload: async (id, apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    await api.cancelDownload(id);
  },

  deleteDownload: async (id, deleteFile, apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    await api.deleteDownload(id, deleteFile);
    set((state) => ({
      downloads: state.downloads.filter((d) => d.id !== id),
    }));
  },

  reset: () => set({ downloads: [] }),
}));
