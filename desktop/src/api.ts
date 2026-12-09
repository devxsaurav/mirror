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

const tauriTransport: MirrorTransport = {
  invoke: <T>(command: string, args?: Record<string, unknown>) => invoke<T>(command, args),
  listen: <T>(event: string, handler: (payload: T) => void) =>
    listen<T>(event, (ev) => handler(ev.payload)),
};

export const api = setMirrorTransport(tauriTransport);

export {
  buildCastPlayRequest,
  formatBytes,
  formatTime,
  MIRROR_EVENTS,
  parseRuntimeSeconds,
  proxyImg,
};
