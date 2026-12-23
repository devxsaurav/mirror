import { memo } from "react";
import {
  Bookmark,
  Cast,
  Compass,
  Download,
  Home,
  PanelLeftClose,
  PanelLeftOpen,
  Search,
  Settings,
  Square,
  Tv,
  WifiOff,
} from "lucide-react";
import { formatTime } from "../api";
import type { Playback } from "../discord";
import type { SavedTvDevice } from "../types";
import { MirrorLogo } from "./MirrorLogo";

export type NavTab = "discover" | "explore" | "watchlist" | "downloads" | "search" | "settings";

export interface MpvLiveStatus extends Playback {
  running: boolean;
}

interface SidebarProps {
  active: NavTab;
  collapsed: boolean;
  isMac?: boolean;
  isFullscreen?: boolean;
  isOffline: boolean;
  offlineReadyCount: number;
  onRetryOnline: () => void;
  onToggleCollapse: () => void;
  onSelect: (tab: NavTab) => void;
  activeDownloadCount: number;
  watchlistCount: number;
  updateBadge?: "available" | "restart" | null;
  mpvStatus: MpvLiveStatus | null;
  onStopMpv: () => void;
  activeTv: SavedTvDevice | null;
  tvReachable: boolean;
  tvPlaybackState: string;
  onOpenTvRemote: () => void;
}

const IS_MAC =
  typeof navigator !== "undefined" &&
  /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent);

export const Sidebar = memo(function Sidebar({
  active,
  collapsed,
  isMac = IS_MAC,
  isFullscreen = false,
  isOffline,
  offlineReadyCount,
  onRetryOnline,
  onToggleCollapse,
  onSelect,
  activeDownloadCount,
  watchlistCount,
  updateBadge,
  mpvStatus,
  onStopMpv,
  activeTv,
  tvReachable,
  tvPlaybackState,
  onOpenTvRemote,
}: SidebarProps) {
  const downloadBadge = isOffline
    ? offlineReadyCount || undefined
    : activeDownloadCount || offlineReadyCount || undefined;

  const items: {
    id: NavTab;
    label: string;
    icon: typeof Compass;
    badge?: number;
  }[] = [
    { id: "discover", label: "Home", icon: Home },
    { id: "explore", label: "Movies", icon: Compass },
    { id: "search", label: "Search", icon: Search },
    { id: "watchlist", label: "Watchlist", icon: Bookmark, badge: watchlistCount || undefined },
    {
      id: "downloads",
      label: "Downloads",
      icon: Download,
      badge: downloadBadge,
    },
  ];

  const labelClass = `sidebar-label ${
    collapsed ? "sidebar-label-closed" : "sidebar-label-open"
  }`;

  const macInset = isMac && !isFullscreen;
  const railPadX = isMac ? "px-[18px]" : "px-3";

  return (
    <aside
      className={`sidebar-rail ${
        isMac
          ? collapsed
            ? "w-[76px]"
            : "w-[224px]"
          : collapsed
            ? "w-[64px]"
            : "w-[216px]"
      } shrink-0 h-full bg-[var(--rail)] border-r border-white/[0.06] flex flex-col select-none`}
    >
      {/* macOS overlay title bar traffic-light safe area + drag handle */}
      {macInset && (
        <div
          data-tauri-drag-region
          className="h-9 w-full shrink-0"
          aria-hidden="true"
        />
      )}

      {/* Brand header — fixed height & fixed 40px left icon anchor */}
      <div
        data-tauri-drag-region={macInset ? true : undefined}
        className={`h-14 ${railPadX} flex items-center shrink-0`}
      >
        <div className="flex items-center min-w-0">
          <div className="w-10 h-10 flex items-center justify-center shrink-0">
            <MirrorLogo size={27} />
          </div>
          <span
            aria-hidden={collapsed}
            className={`${labelClass} font-display text-[15.5px] font-semibold tracking-[-0.025em] text-[var(--ink-primary)] pl-1`}
          >
            Mirror
          </span>
        </div>
      </div>

      {/* Primary navigation — every icon stays pixel-locked during collapse/expand */}
      <nav className={`${railPadX} flex-1 space-y-0.5`}>
        {items.map((item) => {
          const Icon = item.icon;
          const isActive = active === item.id;
          return (
            <button
              key={item.id}
              type="button"
              onClick={() => onSelect(item.id)}
              aria-label={item.label}
              aria-current={isActive ? "page" : undefined}
              title={collapsed ? item.label : undefined}
              className={`btn-press relative w-full h-9 rounded-lg flex items-center overflow-hidden text-[13px] font-medium cursor-pointer ${
                isActive
                  ? "bg-white/[0.08] text-[var(--ink-primary)]"
                  : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] hover:bg-white/[0.035]"
              }`}
            >
              {isActive && (
                <span className="absolute left-0 top-2 bottom-2 w-[2.5px] rounded-r-full bg-[var(--accent)]" />
              )}
              <span className="w-10 h-full flex items-center justify-center shrink-0 relative">
                <Icon
                  className={`h-4 w-4 transition-colors duration-150 ${
                    isActive ? "text-[var(--ink-primary)]" : "text-[var(--ink-muted)]"
                  }`}
                />
                {item.badge !== undefined && (
                  <span
                    className={`absolute top-2 right-2 h-1.5 w-1.5 rounded-full bg-[var(--accent)] transition-opacity duration-150 ${
                      collapsed ? "opacity-100" : "opacity-0"
                    }`}
                  />
                )}
              </span>

              <span
                aria-hidden={collapsed}
                className={`${labelClass} flex-1 flex items-center justify-between pr-2.5`}
              >
                <span>{item.label}</span>
                {item.badge !== undefined && (
                  <span className="tabular-nums text-[11px] text-[var(--ink-secondary)]">
                    {item.badge}
                  </span>
                )}
              </span>
            </button>
          );
        })}
      </nav>

      {/* Live external mpv indicator */}
      {mpvStatus?.running && (
        <div
          className={`px-3 mb-2.5 overflow-hidden transition-[max-height,opacity] duration-200 ease-out ${
            collapsed ? "max-h-0 opacity-0 pointer-events-none" : "max-h-32 opacity-100"
          }`}
        >
          <div className="p-2.5 rounded-lg bg-[var(--surface-1)] border border-white/[0.08] space-y-1 min-w-[180px]">
            <div className="flex items-center justify-between gap-2">
              <span className="inline-flex items-center gap-1.5 text-[11px] font-medium text-[var(--accent)]">
                <Tv className="h-3 w-3 shrink-0" />
                <span>Playing in mpv</span>
              </span>
              <button
                type="button"
                onClick={onStopMpv}
                title="Stop mpv"
                aria-label="Stop mpv playback"
                className="h-5 w-5 rounded bg-white/[0.06] hover:bg-rose-500/20 text-[var(--ink-secondary)] hover:text-rose-200 flex items-center justify-center cursor-pointer"
              >
                <Square className="h-2.5 w-2.5 fill-current" />
              </button>
            </div>
            <p className="text-[12px] font-medium text-[var(--ink-primary)] truncate">
              {mpvStatus.title}
            </p>
            <p className="tabular-nums text-[11px] text-[var(--ink-muted)]">
              {formatTime(mpvStatus.positionSec)}
              {mpvStatus.durationSec > 0 ? ` / ${formatTime(mpvStatus.durationSec)}` : ""}
            </p>
          </div>
        </div>
      )}

      {/* Bottom footer — Offline pill + Settings + Collapse toggle share the exact same 40px icon column */}
      <div className={`${railPadX} py-3 border-t border-white/[0.06] space-y-0.5 shrink-0`}>
        {isOffline && (
          <button
            type="button"
            onClick={onRetryOnline}
            aria-label="Offline — retry connection"
            title="Offline — click to retry connection"
            className="btn-press w-full h-9 rounded-lg flex items-center overflow-hidden text-[13px] font-medium bg-amber-500/10 hover:bg-amber-500/18 text-amber-200 cursor-pointer mb-1"
          >
            <span className="w-10 h-full flex items-center justify-center shrink-0">
              <WifiOff className="h-3.5 w-3.5 text-amber-300" />
            </span>
            <span
              aria-hidden={collapsed}
              className={`${labelClass} flex-1 flex items-center justify-between pr-2.5`}
            >
              <span>Offline</span>
              <span className="tabular-nums text-[10px] text-amber-300/80">
                Retry
              </span>
            </span>
          </button>
        )}

        <button
          type="button"
          onClick={onOpenTvRemote}
          aria-label={
            activeTv
              ? `TV Remote: ${activeTv.name} (${tvReachable ? "Connected" : "Offline"})`
              : "TV Remote"
          }
          title={
            activeTv
              ? `${activeTv.name} (${tvReachable ? "Connected" : "Offline"}) · ${isMac ? "⌘T" : "Ctrl+T"}`
              : `TV Remote (${isMac ? "⌘T" : "Ctrl+T"})`
          }
          className={`btn-press relative w-full h-9 rounded-lg flex items-center overflow-hidden text-[13px] font-medium cursor-pointer ${
            activeTv
              ? "text-[var(--ink-primary)] bg-white/[0.045] hover:bg-white/[0.08]"
              : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] hover:bg-white/[0.035]"
          }`}
        >
          <span className="w-10 h-full flex items-center justify-center shrink-0 relative">
            <Cast
              className={`h-4 w-4 transition-colors duration-150 ${
                activeTv && tvReachable
                  ? "text-[var(--accent)]"
                  : activeTv
                    ? "text-rose-400"
                    : "text-[var(--ink-muted)]"
              }`}
            />
            {activeTv && (
              <span
                className={`absolute top-2 right-2 h-1.5 w-1.5 rounded-full ${
                  !tvReachable || tvPlaybackState === "error"
                    ? "bg-rose-400"
                    : tvPlaybackState === "playing" ||
                        tvPlaybackState === "paused" ||
                        tvPlaybackState === "buffering" ||
                        tvPlaybackState === "otp_required"
                      ? "bg-[var(--accent)]"
                      : "bg-emerald-400"
                }`}
              />
            )}
          </span>
          <span
            aria-hidden={collapsed}
            className={`${labelClass} flex-1 min-w-0 flex items-center justify-between gap-2 pr-2.5`}
          >
            <span className="truncate">{activeTv ? activeTv.name : "TV Remote"}</span>
            {activeTv ? (
              <span
                className={`tabular-nums text-[10px] shrink-0 ${
                  !tvReachable || tvPlaybackState === "error"
                    ? "text-rose-300"
                    : tvPlaybackState === "playing" ||
                        tvPlaybackState === "buffering" ||
                        tvPlaybackState === "otp_required"
                      ? "text-[var(--accent)]"
                      : tvPlaybackState === "paused"
                        ? "text-[var(--ink-secondary)]"
                        : "text-emerald-300/90"
                }`}
              >
                {!tvReachable
                  ? "Offline"
                  : tvPlaybackState === "error"
                    ? "Error"
                    : tvPlaybackState === "otp_required"
                      ? "Sign in"
                      : tvPlaybackState === "buffering"
                        ? "Loading"
                        : tvPlaybackState === "playing"
                          ? "Live"
                          : tvPlaybackState === "paused"
                            ? "Paused"
                            : "Ready"}
              </span>
            ) : (
              <kbd className="tabular-nums text-[10px] text-[var(--ink-muted)] shrink-0">
                {isMac ? "⌘T" : "Ctrl T"}
              </kbd>
            )}
          </span>
        </button>

        <button
          type="button"
          onClick={() => onSelect("settings")}
          aria-label="Settings"
          aria-current={active === "settings" ? "page" : undefined}
          title={
            collapsed
              ? isMac
                ? "Settings (⌘,)"
                : "Settings"
              : isMac
                ? "Settings (⌘,)"
                : undefined
          }
          className={`btn-press relative w-full h-9 rounded-lg flex items-center overflow-hidden text-[13px] font-medium cursor-pointer ${
            active === "settings"
              ? "bg-white/[0.08] text-[var(--ink-primary)]"
              : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] hover:bg-white/[0.035]"
          }`}
        >
          {active === "settings" && (
            <span className="absolute left-0 top-2 bottom-2 w-[2.5px] rounded-r-full bg-[var(--accent)]" />
          )}
          <span className="w-10 h-full flex items-center justify-center shrink-0 relative">
            <Settings
              className={`h-4 w-4 transition-colors duration-150 ${
                active === "settings" ? "text-[var(--ink-primary)]" : "text-[var(--ink-muted)]"
              }`}
            />
            {updateBadge && (
              <span
                className={`absolute top-2 right-2 h-1.5 w-1.5 rounded-full ${
                  updateBadge === "restart" ? "bg-emerald-400" : "bg-[var(--accent)]"
                }`}
              />
            )}
          </span>
          <span
            aria-hidden={collapsed}
            className={`${labelClass} flex-1 flex items-center justify-between pr-2.5`}
          >
            <span>Settings</span>
            {updateBadge === "restart" && (
              <span className="tabular-nums text-[10px] px-1.5 py-0.5 rounded bg-emerald-500/15 text-emerald-300">
                Restart
              </span>
            )}
          </span>
        </button>

        <button
          type="button"
          onClick={onToggleCollapse}
          aria-label={collapsed ? "Expand sidebar" : "Collapse sidebar"}
          title={
            collapsed
              ? `Expand sidebar (${isMac ? "⌘B" : "Ctrl+B"})`
              : `Collapse sidebar (${isMac ? "⌘B" : "Ctrl+B"})`
          }
          className="btn-press w-full h-9 rounded-lg flex max-[900px]:hidden items-center overflow-hidden text-[13px] font-medium text-[var(--ink-muted)] hover:text-[#d4d4dc] hover:bg-white/[0.035] cursor-pointer"
        >
          <span className="w-10 h-full flex items-center justify-center shrink-0">
            {collapsed ? (
              <PanelLeftOpen className="h-4 w-4" />
            ) : (
              <PanelLeftClose className="h-4 w-4" />
            )}
          </span>
          <span
            aria-hidden={collapsed}
            className={`${labelClass} flex-1 flex items-center justify-between pr-2.5`}
          >
            <span>Collapse</span>
            <kbd className="tabular-nums text-[10px] text-[var(--ink-muted)]">
              {isMac ? "⌘B" : "Ctrl B"}
            </kbd>
          </span>
        </button>
      </div>
    </aside>
  );
});
