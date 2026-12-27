import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import {
  buildCastPlayRequest,
  formatBytes,
  formatTime,
  MIRROR_EVENTS,
  parseRuntimeSeconds,
  proxyImg,
  setMirrorTransport,
  type MirrorTransport,
} from "@mirror/client";
import { captureProgressWriter, guardInvoke } from "./profiles/session";

const tauriTransport: MirrorTransport = {
  invoke: guardInvoke(<T>(command: string, args?: Record<string, unknown>) => invoke<T>(command, args)),
  listen: <T>(event: string, handler: (payload: T) => void) =>
    listen<T>(event, (ev) => handler(ev.payload)),
};

export const api = setMirrorTransport(tauriTransport);

export const createProgressWriter = () =>
  captureProgressWriter<Parameters<typeof api.saveProgress>[0]>((progress, playbackId) =>
    invoke<void>("save_progress", { progress, playbackId }),
  );

export {
  buildCastPlayRequest,
  formatBytes,
  formatTime,
  MIRROR_EVENTS,
  parseRuntimeSeconds,
  proxyImg,
};
