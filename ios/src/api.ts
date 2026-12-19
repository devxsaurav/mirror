import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { setMirrorTransport, type MirrorTransport } from "@mirror/client";
import { parseWidgetActionEnvelope, type WidgetActionEnvelope } from "./widgetActions";

const tauriTransport: MirrorTransport = {
  invoke: <T,>(command: string, args?: Record<string, unknown>) => invoke<T>(command, args),
  listen: async <T,>(event: string, handler: (payload: T) => void) => {
    const unlisten = await listen<T>(event, (ev) => handler(ev.payload));
    return unlisten;
  },
};

export const api = setMirrorTransport(tauriTransport);

export async function takePendingWidgetAction(): Promise<WidgetActionEnvelope | null> {
  const raw = await invoke<unknown>("take_pending_widget_action");
  return parseWidgetActionEnvelope(raw);
}

export async function syncWidgets(force = true): Promise<void> {
  await invoke<void>("sync_widgets", { force });
}

/**
 * Registers multiple event listeners without leaking successful subscriptions if one fails
 * or if the owner unmounts while registration is still in flight.
 */
export async function registerListenersSafely(
  registrations: Array<Promise<() => void>>,
  isDisposed: () => boolean,
): Promise<Array<() => void>> {
  const settled = await Promise.allSettled(registrations);
  const active: Array<() => void> = [];
  for (const result of settled) {
    if (result.status !== "fulfilled") continue;
    if (isDisposed()) {
      result.value();
    } else {
      active.push(result.value);
    }
  }
  return active;
}
