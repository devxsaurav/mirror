import { create } from "zustand";
import type { TokenStatus } from "../types.ts";

export interface AuthState {
  tokenStatus: TokenStatus;
  otpOpen: boolean;
  pendingAction: (() => void) | null;

  setTokenStatus: (status: TokenStatus) => void;
  openOtp: (pendingAction?: (() => void) | null) => void;
  closeOtp: () => void;
  completeOtp: (status: TokenStatus) => (() => void) | null;
  reset: () => void;
}

const INITIAL_STATE = {
  tokenStatus: { hasToken: false, issuedAt: null, ageHours: null } as TokenStatus,
  otpOpen: false,
  pendingAction: null as (() => void) | null,
};

export const useAuthStore = create<AuthState>((set, get) => ({
  ...INITIAL_STATE,

  setTokenStatus: (tokenStatus) => set({ tokenStatus }),

  openOtp: (pendingAction = null) => set({ otpOpen: true, pendingAction }),

  closeOtp: () => set({ otpOpen: false, pendingAction: null }),

  completeOtp: (status) => {
    const pending = get().pendingAction;
    set({ tokenStatus: status, otpOpen: false, pendingAction: null });
    return pending;
  },

  reset: () => set({ ...INITIAL_STATE }),
}));
