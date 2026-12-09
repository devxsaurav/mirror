import { create } from "zustand";
import { getMirrorApi, type MirrorApi } from "../bridge.ts";
import type { CastControlRequest, CastPlayRequest, CastSnapshot } from "../types.ts";

export interface CastState {
  castSnapshot: CastSnapshot | null;
  castDrawerOpen: boolean;
  pendingCastPlay: CastPlayRequest | null;
  castDrawerError: string | null;
  castingContentId: string | null;

  setCastSnapshot: (snapshot: CastSnapshot | null) => void;
  loadCastState: (api?: MirrorApi) => Promise<CastSnapshot | null>;
  openCastDrawer: (pendingPlay?: CastPlayRequest | null) => void;
  closeCastDrawer: () => void;
  setCastDrawerError: (err: string | null) => void;
  setPendingCastPlay: (req: CastPlayRequest | null) => void;
  setCastingContentId: (id: string | null) => void;
  sendCastPlay: (req: CastPlayRequest, api?: MirrorApi) => Promise<void>;
  sendCastControl: (cmd: CastControlRequest, api?: MirrorApi) => Promise<void>;
  selectTv: (deviceId: string, api?: MirrorApi) => Promise<void>;
  disconnectTv: (api?: MirrorApi) => Promise<void>;
  forgetTv: (deviceId: string, api?: MirrorApi) => Promise<void>;
  syncTokenToTv: (api?: MirrorApi) => Promise<void>;
  reset: () => void;
}

const INITIAL_STATE = {
  castSnapshot: null as CastSnapshot | null,
  castDrawerOpen: false,
  pendingCastPlay: null as CastPlayRequest | null,
  castDrawerError: null as string | null,
  castingContentId: null as string | null,
};

export const useCastStore = create<CastState>((set) => ({
  ...INITIAL_STATE,

  setCastSnapshot: (castSnapshot) => set({ castSnapshot }),

  loadCastState: async (apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    try {
      const snap = await api.castGetState();
      set({ castSnapshot: snap });
      return snap;
    } catch {
      return null;
    }
  },

  openCastDrawer: (pendingPlay = null) =>
    set({
      castDrawerOpen: true,
      castDrawerError: null,
      ...(pendingPlay !== undefined ? { pendingCastPlay: pendingPlay } : {}),
    }),

  closeCastDrawer: () =>
    set({
      castDrawerOpen: false,
      pendingCastPlay: null,
      castDrawerError: null,
    }),

  setCastDrawerError: (castDrawerError) => set({ castDrawerError }),

  setPendingCastPlay: (pendingCastPlay) => set({ pendingCastPlay }),

  setCastingContentId: (castingContentId) => set({ castingContentId }),

  sendCastPlay: async (req, apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    set({ castingContentId: req.contentId, castDrawerError: null });
    try {
      await api.castPlay(req);
      set({ pendingCastPlay: null, castingContentId: null });
    } catch (e) {
      set({ castDrawerError: String(e), castingContentId: null });
      throw e;
    }
  },

  sendCastControl: async (cmd, apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    await api.castControl(cmd);
  },

  selectTv: async (deviceId, apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    await api.castSelectTv(deviceId);
  },

  disconnectTv: async (apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    await api.castDisconnectTv();
  },

  forgetTv: async (deviceId, apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    await api.castForgetTv(deviceId);
  },

  syncTokenToTv: async (apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    await api.castSyncToken();
  },

  reset: () => set({ ...INITIAL_STATE }),
}));
