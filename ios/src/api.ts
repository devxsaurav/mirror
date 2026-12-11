import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { setMirrorTransport, type MirrorTransport } from "@mirror/client";

const tauriTransport: MirrorTransport = {
  invoke: <T,>(command: string, args?: Record<string, unknown>) => invoke<T>(command, args),
  listen: async <T,>(event: string, handler: (payload: T) => void) => {
    const unlisten = await listen<T>(event, (ev) => handler(ev.payload));
    return unlisten;
  },
};

export const api = setMirrorTransport(tauriTransport);
