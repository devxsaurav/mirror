import {
  buildContinueWatchingTarget,
  type ActivePlaybackTarget,
  type Ott,
  type WatchProgress,
} from "@mirror/client";
import type { MobileTab } from "./layout";

export const WIDGET_ACTION_EVENT = "widget-action";

const VALID_TABS = new Set<MobileTab>(["home", "search", "downloads", "settings"]);
const VALID_OTTS = new Set<Ott>(["nf", "pv", "hs", "anime"]);

export type WidgetAction =
  | { kind: "openTab"; tab: MobileTab }
  | { kind: "openDetail"; ott: Ott; titleId: string }
  | { kind: "resumeItem"; ott: Ott; titleId: string }
  | { kind: "resumeLatest" };

export interface WidgetActionEnvelope {
  id: number;
  action: WidgetAction;
}

export interface WidgetActionDeduper {
  /** Returns `true` the first time a positive envelope ID is seen; `false` on duplicates. */
  claim: (id: number) => boolean;
  /** Returns `true` if the ID has already been claimed. */
  hasSeen: (id: number) => boolean;
}

export function createWidgetActionDeduper(maxRemembered = 64): WidgetActionDeduper {
  const seen = new Set<number>();
  const order: number[] = [];

  return {
    claim(id: number): boolean {
      if (!Number.isSafeInteger(id) || id <= 0) return false;
      if (seen.has(id)) return false;
      seen.add(id);
      order.push(id);
      while (order.length > maxRemembered) {
        const oldest = order.shift();
        if (oldest !== undefined) seen.delete(oldest);
      }
      return true;
    },
    hasSeen(id: number): boolean {
      return seen.has(id);
    },
  };
}

function parseOtt(raw: unknown): Ott | null {
  if (typeof raw !== "string") return null;
  const clean = raw.trim().toLowerCase() as Ott;
  return VALID_OTTS.has(clean) ? clean : null;
}

function parseTab(raw: unknown): MobileTab | null {
  if (typeof raw !== "string") return null;
  const clean = raw.trim().toLowerCase() as MobileTab;
  return VALID_TABS.has(clean) ? clean : null;
}

/** Validates an unknown payload from Tauri IPC/events into a typed `WidgetActionEnvelope`. */
export function parseWidgetActionEnvelope(raw: unknown): WidgetActionEnvelope | null {
  if (!raw || typeof raw !== "object") return null;
  const obj = raw as Record<string, unknown>;
  const id = obj.id;
  if (typeof id !== "number" || !Number.isSafeInteger(id) || id <= 0) return null;

  const actionObj = obj.action;
  if (!actionObj || typeof actionObj !== "object") return null;
  const act = actionObj as Record<string, unknown>;
  const kind = act.kind;

  if (kind === "openTab") {
    const tab = parseTab(act.tab);
    return tab ? { id, action: { kind: "openTab", tab } } : null;
  }

  if (kind === "openDetail") {
    const ott = parseOtt(act.ott);
    const titleId = typeof act.titleId === "string" ? act.titleId.trim() : "";
    return ott && titleId ? { id, action: { kind: "openDetail", ott, titleId } } : null;
  }

  if (kind === "resumeItem") {
    const ott = parseOtt(act.ott);
    const titleId = typeof act.titleId === "string" ? act.titleId.trim() : "";
    return ott && titleId ? { id, action: { kind: "resumeItem", ott, titleId } } : null;
  }

  if (kind === "resumeLatest") {
    return { id, action: { kind: "resumeLatest" } };
  }

  return null;
}

export function findContinueWatchingItem(
  continueWatching: WatchProgress[],
  ott: Ott,
  titleId: string,
): WatchProgress | null {
  const normalizedTitleId = titleId.trim();
  if (!normalizedTitleId) return null;
  return (
    continueWatching.find(
      (item) => item.ott === ott && item.titleId.trim() === normalizedTitleId,
    ) ?? null
  );
}

export interface WidgetActionHandlers {
  isRegular: () => boolean;
  getActiveTab: () => MobileTab;
  setActiveTab: (tab: MobileTab) => void;
  openDetail: (ott: Ott, titleId: string) => void;
  closeDetail: () => void;
  getContinueWatching: () => WatchProgress[];
  refreshLibrary: () => Promise<void>;
  ensureDownloadsLoaded?: () => Promise<void>;
  launchNativePlayback: (target: ActivePlaybackTarget) => Promise<void>;
  playHeroNow: (ott: Ott, titleId: string) => Promise<void>;
}

/** Resolves and executes a validated widget deep-link action against the iOS app shell. */
export async function executeWidgetAction(
  action: WidgetAction,
  handlers: WidgetActionHandlers,
): Promise<void> {
  switch (action.kind) {
    case "openTab": {
      handlers.setActiveTab(action.tab);
      if (!handlers.isRegular()) {
        handlers.closeDetail();
      }
      return;
    }

    case "openDetail": {
      if (handlers.getActiveTab() !== "home") {
        handlers.setActiveTab("home");
      }
      handlers.openDetail(action.ott, action.titleId);
      return;
    }

    case "resumeItem": {
      await handlers.ensureDownloadsLoaded?.();
      let matched = findContinueWatchingItem(
        handlers.getContinueWatching(),
        action.ott,
        action.titleId,
      );
      if (!matched) {
        await handlers.refreshLibrary();
        matched = findContinueWatchingItem(
          handlers.getContinueWatching(),
          action.ott,
          action.titleId,
        );
      }
      if (matched) {
        await handlers.launchNativePlayback(buildContinueWatchingTarget(matched));
      } else {
        await handlers.playHeroNow(action.ott, action.titleId);
      }
      return;
    }

    case "resumeLatest": {
      await handlers.ensureDownloadsLoaded?.();
      let list = handlers.getContinueWatching();
      if (list.length === 0) {
        await handlers.refreshLibrary();
        list = handlers.getContinueWatching();
      }
      const top = list[0];
      if (top) {
        await handlers.launchNativePlayback(buildContinueWatchingTarget(top));
      } else {
        handlers.setActiveTab("home");
        if (!handlers.isRegular()) {
          handlers.closeDetail();
        }
      }
      return;
    }
  }
}
