import { useExitPresence } from "@mirror/ui";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  ArrowLeft,
  ArrowLeftRight,
  Captions,
  Cast,
  Check,
  CheckCircle2,
  ChevronRight,
  ClipboardPaste,
  Globe,
  Headphones,
  HelpCircle,
  Loader2,
  LockOpen,
  Pause,
  Play,
  Radar,
  RefreshCw,
  RotateCcw,
  RotateCw,
  SkipForward,
  SlidersHorizontal,
  Square,
  Trash2,
  Tv,
  Unlink,
  Wifi,
  X,
} from "lucide-react";
import { api, formatTime, proxyImg } from "../api";
import type {
  CastControlAction,
  CastPairingPayload,
  CastPlayRequest,
  CastPlaybackStatus,
  CastSnapshot,
  DiscoveredTv,
  SavedTvDevice,
  TvTokenSyncState,
} from "../types";
import { isCastStatusActive } from "./CastMiniBar";

type DrawerRoute =
  | { kind: "remote" }
  | { kind: "tracks"; tab: TrackTab }
  | { kind: "picker" }
  | { kind: "pin"; tv: DiscoveredTv }
  | { kind: "manual" }
  | { kind: "confirm"; payload: CastPairingPayload };

type TrackTab = "audio" | "subtitles" | "quality";

const IS_MAC =
  typeof navigator !== "undefined" &&
  /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent);

interface TvRemoteDrawerProps {
  open: boolean;
  snapshot: CastSnapshot;
  proxyBaseUrl: string;
  pendingPlay: CastPlayRequest | null;
  initialError: string | null;
  isMac?: boolean;
  onClearInitialError: () => void;
  onNeedDesktopOtp: (queuedCast: CastPlayRequest | null) => void;
  onPlaySent: (tvName: string) => void;
  onToast: (msg: string) => void;
  onClose: () => void;
}

const QUALITY_OPTIONS: { height: number; label: string }[] = [
  { height: 0, label: "Auto (Recommended)" },
  { height: 1080, label: "1080p HD" },
  { height: 720, label: "720p HD" },
  { height: 480, label: "480p SD" },
];

/** Turns raw Android emulator / SDK build IDs like `sdk_google_atv64_x86_64` into a friendly label. */
function friendlyTvName(raw: string): string {
  const clean = raw.trim();
  if (!clean) return "Mirror TV";
  if (/^(sdk_|aosp_|generic_|emulator)/i.test(clean)) {
    return "Android TV";
  }
  return clean;
}

export function TvRemoteDrawer({
  open,
  snapshot,
  proxyBaseUrl,
  pendingPlay,
  initialError,
  isMac = IS_MAC,
  onClearInitialError,
  onNeedDesktopOtp,
  onPlaySent,
  onToast,
  onClose,
}: TvRemoteDrawerProps) {
  const {
    savedTvs,
    activeTv,
    discoveredTvs,
    status,
    reachable,
    isScanning,
    subnetScanProgress,
    lastSubnetScanFound,
    tokenSyncState,
  } = snapshot;

  const [route, setRoute] = useState<DrawerRoute>(() =>
    activeTv && !pendingPlay ? { kind: "remote" } : { kind: "picker" },
  );
  const [errorBanner, setErrorBanner] = useState<string | null>(initialError);
  const drawerRef = useRef<HTMLElement | null>(null);

  useEffect(() => {
    setErrorBanner(initialError);
  }, [initialError]);

  // Reset initial route & move focus into drawer each time it opens
  useEffect(() => {
    if (!open) return;
    if (!activeTv || pendingPlay) {
      setRoute({ kind: "picker" });
    } else {
      setRoute({ kind: "remote" });
    }
    const frame = requestAnimationFrame(() => {
      const container = drawerRef.current;
      if (!container) return;
      if (!container.contains(document.activeElement)) {
        const firstFocusable = container.querySelector<HTMLElement>(
          'input:not(:disabled), button:not(:disabled), [tabindex="0"]',
        );
        (firstFocusable ?? container).focus();
      }
    });
    return () => cancelAnimationFrame(frame);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open]);

  // If active TV gets disconnected/revoked while viewing remote/tracks, bounce cleanly to picker
  useEffect(() => {
    if (!activeTv && (route.kind === "remote" || route.kind === "tracks")) {
      setRoute({ kind: "picker" });
    }
  }, [activeTv, route.kind]);

  const isPickerFamily =
    route.kind === "picker" ||
    route.kind === "pin" ||
    route.kind === "manual" ||
    route.kind === "confirm";

  // Run LAN discovery (mDNS + UDP :8788) strictly while picker/pairing views are open
  useEffect(() => {
    if (open && isPickerFamily) {
      api.castStartDiscovery().catch(() => {});
      return () => {
        api.castStopDiscovery().catch(() => {});
      };
    }
    api.castStopDiscovery().catch(() => {});
  }, [open, isPickerFamily]);

  // Switch Rust poller to fast 2.5s cadence while remote panel is open
  const remoteVisible = open && activeTv !== null && !isPickerFamily;
  useEffect(() => {
    api.castSetRemoteActive(remoteVisible).catch(() => {});
    return () => {
      api.castSetRemoteActive(false).catch(() => {});
    };
  }, [remoteVisible]);

  const sendControl = useCallback(
    async (
      action: CastControlAction,
      opts?: { positionMs?: number; deltaMs?: number; value?: string },
    ) => {
      try {
        await api.castControl({
          action,
          positionMs: opts?.positionMs,
          deltaMs: opts?.deltaMs,
          value: opts?.value,
        });
      } catch (e) {
        onToast(`Could not reach ${activeTv?.name ?? "TV"}`);
      }
    },
    [activeTv?.name, onToast],
  );

  // Keyboard ergonomics inside drawer: Esc navigates back/closes, Tab stays trapped inside drawer,
  // and Space/Arrows control TV playback without hijacking React onKeyDown inside PIN/text inputs.
  useEffect(() => {
    if (!open) return;
    const onKeyDown = (e: KeyboardEvent) => {
      const inInput =
        e.target instanceof HTMLInputElement ||
        e.target instanceof HTMLTextAreaElement ||
        e.target instanceof HTMLSelectElement;

      if (e.key === "Tab" && drawerRef.current) {
        const focusables = Array.from(
          drawerRef.current.querySelectorAll<HTMLElement>(
            'button:not(:disabled), input:not(:disabled), [href], [tabindex]:not([tabindex="-1"])',
          ),
        ).filter((el) => el.offsetParent !== null);
        if (focusables.length > 0) {
          const first = focusables[0];
          const last = focusables[focusables.length - 1];
          const activeEl = document.activeElement as HTMLElement | null;
          if (e.shiftKey) {
            if (!activeEl || !drawerRef.current.contains(activeEl) || activeEl === first) {
              e.preventDefault();
              last.focus();
            }
          } else if (!activeEl || !drawerRef.current.contains(activeEl) || activeEl === last) {
            e.preventDefault();
            first.focus();
          }
        }
        return;
      }

      if (e.key === "Escape") {
        e.preventDefault();
        if (route.kind === "tracks") {
          setRoute({ kind: "remote" });
        } else if (route.kind === "pin" || route.kind === "manual" || route.kind === "confirm") {
          setRoute({ kind: "picker" });
        } else {
          onClose();
        }
        return;
      }

      if (e.ctrlKey || e.metaKey) {
        return;
      }

      if (inInput) {
        return;
      }

      // If focus is already on the timeline slider, let the slider's own onKeyDown handle Left/Right
      const onSlider =
        e.target instanceof HTMLElement && e.target.getAttribute("role") === "slider";

      if (route.kind === "remote" && activeTv && reachable && isCastStatusActive(status.state)) {
        if (e.code === "Space" || e.key.toLowerCase() === "k") {
          e.preventDefault();
          sendControl("toggle");
        } else if (!onSlider && e.key === "ArrowLeft") {
          e.preventDefault();
          sendControl("seek_delta", { deltaMs: -10_000 });
        } else if (!onSlider && e.key === "ArrowRight") {
          e.preventDefault();
          sendControl("seek_delta", { deltaMs: 10_000 });
        }
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [open, route.kind, activeTv, reachable, status.state, onClose, sendControl]);

  const dispatchPendingPlayIfAny = useCallback(
    async (tv: SavedTvDevice) => {
      if (!pendingPlay) return;
      try {
        await api.castPlay(pendingPlay);
        setErrorBanner(null);
        onClearInitialError();
        onPlaySent(tv.name);
        setRoute({ kind: "remote" });
      } catch (e) {
        const msg = `Could not reach ${tv.name}`;
        setErrorBanner(msg);
        onToast(msg);
      }
    },
    [pendingPlay, onClearInitialError, onPlaySent, onToast],
  );

  const handleUnlockTv = useCallback(
    async (tv: SavedTvDevice) => {
      if (tokenSyncState === "needs_desktop_otp") {
        onNeedDesktopOtp(pendingPlay);
        return;
      }
      try {
        await api.castSyncToken();
        const fresh = await api.castRefreshStatus();
        if (fresh.status.state === "otp_required") {
          onNeedDesktopOtp(pendingPlay);
        } else {
          onToast(`Playback verified on ${tv.name}`);
        }
      } catch {
        onNeedDesktopOtp(pendingPlay);
      }
    },
    [tokenSyncState, pendingPlay, onNeedDesktopOtp, onToast],
  );

  const present = useExitPresence(open);
  if (!present) return null;

  return (
    <div
      data-closing={!open}
      inert={!open}
      className="animate-backdrop fixed inset-0 z-[60] bg-black/60 flex justify-end"
      onClick={onClose}
    >
      <aside
        ref={drawerRef}
        role="dialog"
        aria-modal="true"
        aria-label="TV Remote"
        tabIndex={-1}
        onClick={(e) => e.stopPropagation()}
        className={`animate-drawer w-full max-w-[404px] h-full bg-[var(--surface-1)] border-l border-white/[0.08] shadow-2xl flex flex-col overflow-hidden outline-none ${
          isMac ? "max-[480px]:pt-9" : ""
        }`}
      >
        {/* Drawer top bar */}
        <div className="h-14 px-5 border-b border-[var(--hairline)] flex items-center justify-between gap-3 shrink-0">
          <div className="flex items-center gap-2 min-w-0">
            <Cast className="h-4 w-4 text-[var(--accent)] shrink-0" />
            <span className="font-display text-[15px] font-semibold text-[var(--ink-primary)] truncate">
              TV Remote
            </span>
          </div>
          <button
            type="button"
            aria-label="Close TV Remote"
            onClick={onClose}
            className="btn-press h-7.5 w-7.5 rounded-lg hover:bg-white/[0.08] text-[var(--ink-muted)] hover:text-[var(--ink-primary)] flex items-center justify-center cursor-pointer"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        {/* Scrollable body */}
        <div className="flex-1 overflow-y-auto px-5 py-5 space-y-4">
          {errorBanner && (
            <div className="rounded-xl bg-rose-500/10 border border-rose-500/30 px-3.5 py-2.5 flex items-center gap-2.5">
              <p className="text-[13px] text-rose-200 flex-1 leading-snug">
                {errorBanner}
              </p>
              <button
                type="button"
                aria-label="Dismiss error"
                onClick={() => {
                  setErrorBanner(null);
                  onClearInitialError();
                }}
                className="p-1 rounded hover:bg-rose-500/20 text-rose-300 cursor-pointer shrink-0"
              >
                <X className="h-3.5 w-3.5" />
              </button>
            </div>
          )}

          {route.kind === "remote" && activeTv && (
            <RemoteControllerView
              tv={activeTv}
              status={status}
              reachable={reachable}
              tokenSyncState={tokenSyncState}
              pendingPlay={pendingPlay}
              proxyBaseUrl={proxyBaseUrl}
              onSwitchTv={() => setRoute({ kind: "picker" })}
              onRetryConnection={() => {
                api.castRefreshStatus().catch(() => {});
              }}
              onPlayPending={() => dispatchPendingPlayIfAny(activeTv)}
              onUnlockTv={() => handleUnlockTv(activeTv)}
              onDismissError={() => {
                api.castClearError().catch(() => {});
              }}
              onOpenTrackTab={(tab) => setRoute({ kind: "tracks", tab })}
              onControl={sendControl}
              onDisconnect={() => {
                api.castDisconnectTv().catch(() => {});
                setRoute({ kind: "picker" });
              }}
            />
          )}

          {route.kind === "tracks" && activeTv && (
            <TrackPickerView
              initialTab={route.tab}
              status={status}
              onBack={() => setRoute({ kind: "remote" })}
              onSelectAudio={(trackId) => {
                sendControl("set_audio", { value: trackId });
              }}
              onSelectSubtitle={(subVal) => {
                sendControl("set_subtitle", { value: subVal });
              }}
              onSelectQuality={(height) => {
                sendControl("set_quality", { value: String(height) });
              }}
            />
          )}

          {route.kind === "picker" && (
            <DevicePickerView
              savedTvs={savedTvs}
              discoveredTvs={discoveredTvs}
              activeTv={activeTv}
              activeReachable={reachable}
              pendingPlay={pendingPlay}
              isScanning={isScanning}
              subnetScanProgress={subnetScanProgress}
              lastSubnetScanFound={lastSubnetScanFound}
              onOpenRemote={() => setRoute({ kind: "remote" })}
              onRefreshDiscovery={() => {
                api.castStartDiscovery().catch(() => {});
              }}
              onSelectSavedTv={async (tv) => {
                try {
                  const selected = await api.castSelectTv(tv.deviceId);
                  if (pendingPlay) {
                    await dispatchPendingPlayIfAny(selected);
                  } else {
                    setRoute({ kind: "remote" });
                  }
                } catch (e) {
                  onToast("Couldn’t connect. Check your TV and try again.");
                }
              }}
              onDisconnectActive={() => {
                api.castDisconnectTv().catch(() => {});
              }}
              onForgetTv={(deviceId) => {
                api.castForgetTv(deviceId).catch(() => {});
              }}
              onSelectUnpaired={(tv) => setRoute({ kind: "pin", tv })}
              onStartSubnetScan={() => {
                api.castStartSubnetScan().catch(() => {});
              }}
              onStopSubnetScan={() => {
                api.castStopSubnetScan().catch(() => {});
              }}
              onOpenManual={() => setRoute({ kind: "manual" })}
            />
          )}

          {route.kind === "pin" && (
            <PinEntryView
              target={route.tv}
              onBack={() => setRoute({ kind: "picker" })}
              onPaired={async (savedTv) => {
                onToast(`Connected to ${savedTv.name}`);
                if (pendingPlay) {
                  await dispatchPendingPlayIfAny(savedTv);
                } else {
                  setRoute({ kind: "remote" });
                }
              }}
            />
          )}

          {route.kind === "manual" && (
            <ManualIpView
              onBack={() => setRoute({ kind: "picker" })}
              onParsedLink={(payload) => setRoute({ kind: "confirm", payload })}
              onAlreadyPaired={async (savedTv) => {
                try {
                  const selected = await api.castSelectTv(savedTv.deviceId);
                  onToast(`Connected to ${selected.name}`);
                  if (pendingPlay) {
                    await dispatchPendingPlayIfAny(selected);
                  } else {
                    setRoute({ kind: "remote" });
                  }
                } catch (e) {
                  onToast("Couldn’t connect. Check your TV and try again.");
                }
              }}
              onNeedsPin={(tv) => setRoute({ kind: "pin", tv })}
            />
          )}

          {route.kind === "confirm" && (
            <LinkConfirmView
              payload={route.payload}
              onCancel={() =>
                setRoute(
                  activeTv && !pendingPlay ? { kind: "remote" } : { kind: "picker" },
                )
              }
              onPaired={async (savedTv) => {
                onToast(`Connected to ${savedTv.name}`);
                if (pendingPlay) {
                  await dispatchPendingPlayIfAny(savedTv);
                } else {
                  setRoute({ kind: "remote" });
                }
              }}
            />
          )}
        </div>
      </aside>
    </div>
  );
}

/* ─────────────────────────────────────────────────────────────────────────── */
/*  1. REMOTE CONTROLLER VIEW                                                  */
/* ─────────────────────────────────────────────────────────────────────────── */

interface RemoteControllerViewProps {
  tv: SavedTvDevice;
  status: CastPlaybackStatus;
  reachable: boolean;
  tokenSyncState: TvTokenSyncState;
  pendingPlay: CastPlayRequest | null;
  proxyBaseUrl: string;
  onSwitchTv: () => void;
  onRetryConnection: () => void;
  onPlayPending: () => void;
  onUnlockTv: () => void;
  onDismissError: () => void;
  onOpenTrackTab: (tab: TrackTab) => void;
  onControl: (
    action: CastControlAction,
    opts?: { positionMs?: number; deltaMs?: number; value?: string },
  ) => void;
  onDisconnect: () => void;
}

function RemoteControllerView({
  tv,
  status,
  reachable,
  tokenSyncState,
  pendingPlay,
  proxyBaseUrl,
  onSwitchTv,
  onRetryConnection,
  onPlayPending,
  onUnlockTv,
  onDismissError,
  onOpenTrackTab,
  onControl,
  onDisconnect,
}: RemoteControllerViewProps) {
  const isAutoSyncing = tokenSyncState === "auto_syncing";
  const needsOtpUnlock = status.state === "otp_required" && !isAutoSyncing;
  const active = isCastStatusActive(status.state);

  const dotClass = !reachable
    ? "bg-rose-400"
    : active
      ? "bg-[var(--accent)]"
      : "bg-emerald-400";

  const stateLabel = !reachable
    ? "Offline"
    : isAutoSyncing
      ? "Verifying playback…"
      : needsOtpUnlock
        ? "Verification needed"
        : status.state === "playing"
          ? "Playing on TV"
          : status.state === "paused"
            ? "Paused on TV"
            : status.state === "buffering"
              ? "Buffering…"
              : "Connected";

  const displayName = friendlyTvName(tv.name);

  return (
    <div className="space-y-4">
      {/* Compact Device Header */}
      <div className="flex items-center justify-between gap-3">
        <div className="min-w-0">
          <h2 className="font-display text-[18px] font-semibold text-[var(--ink-primary)] truncate">
            {displayName}
          </h2>
          <div className="flex items-center gap-2 mt-0.5">
            <span className={`h-2 w-2 rounded-full shrink-0 ${dotClass}`} />
            <span
              className={`text-[12px] ${
                !reachable ? "text-rose-300" : "text-[var(--ink-secondary)]"
              }`}
            >
              {stateLabel}
            </span>
            <span className="font-mono-num text-[11px] text-[var(--ink-muted)] truncate">
              {tv.host}
            </span>
          </div>
        </div>
        <button
          type="button"
          onClick={onSwitchTv}
          className="btn-press h-8.5 px-3 rounded-lg bg-[var(--surface-2)] hover:bg-white/[0.09] border border-white/[0.08] text-[12px] font-medium text-[var(--ink-primary)] inline-flex items-center gap-1.5 shrink-0 cursor-pointer"
        >
          <ArrowLeftRight className="h-3.5 w-3.5 text-[var(--ink-secondary)]" />
          <span>Switch</span>
        </button>
      </div>

      {/* Auto-sync calm notice */}
      {isAutoSyncing && (
        <div className="rounded-xl bg-[var(--accent)]/10 border border-[var(--accent)]/30 px-3.5 py-3 flex items-center gap-3">
          <Loader2 className="h-4 w-4 text-[var(--accent)] animate-spin shrink-0" />
          <span className="text-[13px] text-[var(--ink-primary)]">
            Signing in on {displayName}…
          </span>
        </div>
      )}

      {/* OTP Sign-in Unlock Card (only when auto-sync proved desktop needs OTP) */}
      {needsOtpUnlock && (
        <div className="rounded-xl bg-[var(--surface-2)] border border-[var(--accent)]/40 p-4 space-y-3">
          <div className="flex items-center gap-3">
            <div className="h-9 w-9 rounded-full bg-[var(--accent)]/15 flex items-center justify-center shrink-0">
              <LockOpen className="h-4 w-4 text-[var(--accent)]" />
            </div>
            <div className="min-w-0 flex-1">
              <div className="text-[14px] font-semibold text-[var(--ink-primary)]">
                Verify playback
              </div>
              <p className="text-[12px] text-[var(--ink-secondary)] leading-snug mt-0.5">
                Once verified, {displayName} will start playing automatically.
              </p>
            </div>
          </div>
          <button
            type="button"
            onClick={onUnlockTv}
            className="btn-press w-full h-9.5 rounded-lg bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] text-[13px] font-semibold cursor-pointer"
          >
            Verify playback
          </button>
        </div>
      )}

      {/* Offline recovery card */}
      {!reachable ? (
        <div className="rounded-xl bg-[var(--surface-2)] border border-white/[0.08] p-4 space-y-3">
          <div>
            <div className="text-[14px] font-semibold text-[var(--ink-primary)]">
              Can&apos;t reach {displayName}
            </div>
            <p className="text-[12px] text-[var(--ink-secondary)] leading-relaxed mt-0.5">
              Make sure Mirror TV is open on your television and both devices are on the same Wi-Fi.
            </p>
          </div>
          <div className="grid grid-cols-2 gap-2.5">
            <button
              type="button"
              onClick={onRetryConnection}
              className="btn-press h-9 rounded-lg bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] text-[13px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer"
            >
              <RefreshCw className="h-3.5 w-3.5" />
              <span>Try again</span>
            </button>
            <button
              type="button"
              onClick={onSwitchTv}
              className="btn-press h-9 rounded-lg bg-white/[0.06] hover:bg-white/[0.1] border border-white/[0.08] text-[13px] font-medium text-[var(--ink-primary)] cursor-pointer"
            >
              Switch TV
            </button>
          </div>
        </div>
      ) : status.state === "error" ? (
        <div className="rounded-xl bg-rose-500/10 border border-rose-500/35 px-3.5 py-3 flex items-center gap-3">
          <div className="min-w-0 flex-1">
            <div className="text-[13px] font-semibold text-[var(--ink-primary)] truncate">
              {status.title || "Playback failed on TV"}
            </div>
            <p className="text-[12px] text-rose-300 mt-0.5">
              {"Try playing this title again."}
            </p>
          </div>
          <button
            type="button"
            onClick={onDismissError}
            className="btn-press px-2.5 py-1.5 rounded-md hover:bg-white/[0.08] text-[12px] font-medium text-[var(--ink-primary)] cursor-pointer shrink-0"
          >
            Dismiss
          </button>
        </div>
      ) : null}

      {/* ACTIVE PLAYBACK CONTROLLER */}
      {active && reachable ? (
        <>
          <ActivePlaybackDeck
            status={status}
            proxyBaseUrl={proxyBaseUrl}
            onOpenTrackTab={onOpenTrackTab}
            onControl={onControl}
          />
          <p className="text-xs leading-relaxed text-[var(--ink-secondary)]">
            Progress syncs only for casts started here since Mirror opened. Older TVs may not support sync.
          </p>
        </>
      ) : reachable && !needsOtpUnlock && status.state !== "error" ? (
        /* Connected & Idle */
        <div className="rounded-xl bg-[var(--surface-2)] border border-[var(--hairline)] p-4 space-y-3">
          <div className="flex items-center gap-3">
            <div className="h-10 w-10 rounded-full bg-[var(--accent)]/15 flex items-center justify-center shrink-0">
              <Tv className="h-4.5 w-4.5 text-[var(--accent)]" />
            </div>
            <div className="min-w-0 flex-1">
              <div className="text-[14px] font-semibold text-[var(--ink-primary)] truncate">
                {pendingPlay ? pendingPlay.title : `Ready on ${displayName}`}
              </div>
              <p className="text-[12px] text-[var(--ink-secondary)] leading-snug mt-0.5">
                {pendingPlay
                  ? "Click below to start playing on your TV."
                  : "Pick any movie or episode in Mirror and click Cast to TV."}
              </p>
            </div>
          </div>
          {pendingPlay && (
            <button
              type="button"
              onClick={onPlayPending}
              className="btn-press w-full h-9.5 rounded-lg bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] text-[13px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer"
            >
              <Play className="h-3.5 w-3.5 fill-current translate-x-[0.5px]" />
              <span className="truncate">Play on {displayName}</span>
            </button>
          )}
        </div>
      ) : null}

      {/* Isolated Utility Footer */}
      <div className="pt-3 border-t border-[var(--hairline)] flex items-center justify-between gap-2">
        {active && reachable ? (
          <button
            type="button"
            onClick={() => onControl("stop")}
            className="btn-press h-8.5 px-2.5 rounded-lg hover:bg-rose-500/12 text-[12px] font-medium text-rose-400 hover:text-rose-300 inline-flex items-center gap-1.5 cursor-pointer"
          >
            <Square className="h-3 w-3 fill-current" />
            <span>Stop Playback</span>
          </button>
        ) : (
          <span />
        )}
        <button
          type="button"
          onClick={onDisconnect}
          className="btn-press h-8.5 px-2.5 rounded-lg hover:bg-white/[0.06] text-[12px] font-medium text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] inline-flex items-center gap-1.5 cursor-pointer"
        >
          <Unlink className="h-3.5 w-3.5" />
          <span>Disconnect</span>
        </button>
      </div>
    </div>
  );
}

/* ─────────────────────────────────────────────────────────────────────────── */
/*  ACTIVE PLAYBACK DECK (SCRUBBER + TRANSPORT + 1x3 STREAM DOCK)              */
/* ─────────────────────────────────────────────────────────────────────────── */

interface ActivePlaybackDeckProps {
  status: CastPlaybackStatus;
  proxyBaseUrl: string;
  onOpenTrackTab: (tab: TrackTab) => void;
  onControl: (
    action: CastControlAction,
    opts?: { positionMs?: number; deltaMs?: number; value?: string },
  ) => void;
}

function ActivePlaybackDeck({
  status,
  proxyBaseUrl,
  onOpenTrackTab,
  onControl,
}: ActivePlaybackDeckProps) {
  const [displayPosMs, setDisplayPosMs] = useState(status.positionMs);
  const [scrubbing, setScrubbing] = useState(false);
  const [scrubFraction, setScrubFraction] = useState(0);
  const [showRemaining, setShowRemaining] = useState(false);
  const trackRef = useRef<HTMLDivElement | null>(null);

  // Smooth 1s local tick interpolation between 2.5s LAN status polls
  useEffect(() => {
    setDisplayPosMs(status.positionMs);
    if (scrubbing || status.state !== "playing" || status.durationMs <= 0) return;
    const id = window.setInterval(() => {
      setDisplayPosMs((prev) => Math.min(status.durationMs, prev + 1000));
    }, 1000);
    return () => window.clearInterval(id);
  }, [status.contentId, status.positionMs, status.state, status.durationMs, scrubbing]);

  const ratioFromClientX = (clientX: number) => {
    const el = trackRef.current;
    if (!el) return 0;
    const rect = el.getBoundingClientRect();
    if (rect.width <= 0) return 0;
    return Math.max(0, Math.min(1, (clientX - rect.left) / rect.width));
  };

  const liveFraction =
    status.durationMs > 0
      ? Math.max(0, Math.min(1, displayPosMs / status.durationMs))
      : 0;
  const shownFraction = scrubbing ? scrubFraction : liveFraction;
  const shownMs = scrubbing
    ? Math.round(scrubFraction * status.durationMs)
    : displayPosMs;
  const remainingMs = Math.max(0, status.durationMs - shownMs);

  const isPlaying = status.state === "playing";
  const isBuffering = status.state === "buffering";

  const artworkRaw = status.backdrop || status.poster;
  const artworkSrc = artworkRaw ? proxyImg(proxyBaseUrl, artworkRaw) : "";

  const activeAudioLabel =
    status.audioTracks
      .find((t) => t.selected)
      ?.label.split(" (")[0] ||
    status.audioTracks[0]?.label.split(" (")[0] ||
    "Default";
  const activeSubLabel =
    status.subtitleTracks
      .find((t) => t.id === status.activeSubtitleId)
      ?.label.split(" (")[0] || "Off";
  const activeQualityLabel =
    status.maxHeight > 0 ? `${status.maxHeight}p` : "Auto";
  const audioEnabled = status.audioTracks.length > 1;
  const subsEnabled = status.subtitleTracks.length > 0;
  const formattedEpisodeSubtitle = (() => {
    const label = status.episodeLabel.trim();
    const epTitle = status.episodeTitle.trim();
    if (!label) return epTitle;
    if (!epTitle) return label;
    if (label.toLowerCase().includes(epTitle.toLowerCase())) return label;
    return `${label} · ${epTitle}`;
  })();

  return (
    <div className="space-y-4">
      {/* Now Playing Hero Strip */}
      <div className="rounded-xl bg-[var(--surface-2)] border border-[var(--hairline)] p-3 flex items-center gap-3">
        <div className="w-[84px] h-[50px] rounded-lg overflow-hidden bg-[var(--surface-inset)] border border-white/[0.08] shrink-0 flex items-center justify-center">
          {artworkSrc ? (
            <img
              src={artworkSrc}
              alt=""
              className="w-full h-full object-cover"
              decoding="async"
            />
          ) : (
            <Tv className="h-4.5 w-4.5 text-[var(--accent)]" />
          )}
        </div>
        <div className="min-w-0 flex-1">
          <div className="text-[14px] font-semibold text-[var(--ink-primary)] truncate">
            {status.title || "Now Playing"}
          </div>
          {formattedEpisodeSubtitle ? (
            <div className="text-[12px] text-[var(--ink-secondary)] truncate mt-0.5">
              {formattedEpisodeSubtitle}
            </div>
          ) : isBuffering ? (
            <div className="text-[12px] text-[var(--accent)] mt-0.5">Loading stream…</div>
          ) : null}
        </div>
      </div>

      {/* Cinema Timeline Scrubber */}
      {status.durationMs > 0 && (
        <div className="space-y-1.5">
          <div
            ref={trackRef}
            role="slider"
            tabIndex={0}
            aria-label="TV playback timeline"
            aria-valuemin={0}
            aria-valuemax={Math.round(status.durationMs / 1000)}
            aria-valuenow={Math.round(shownMs / 1000)}
            onPointerDown={(e) => {
              e.currentTarget.setPointerCapture(e.pointerId);
              const r = ratioFromClientX(e.clientX);
              setScrubbing(true);
              setScrubFraction(r);
            }}
            onPointerMove={(e) => {
              if (!scrubbing) return;
              setScrubFraction(ratioFromClientX(e.clientX));
            }}
            onPointerUp={(e) => {
              if (!scrubbing) return;
              if (e.currentTarget.hasPointerCapture(e.pointerId)) {
                e.currentTarget.releasePointerCapture(e.pointerId);
              }
              const r = ratioFromClientX(e.clientX);
              const targetMs = Math.round(r * status.durationMs);
              setDisplayPosMs(targetMs);
              setScrubbing(false);
              onControl("seek", { positionMs: targetMs });
            }}
            onPointerCancel={() => setScrubbing(false)}
            onLostPointerCapture={() => setScrubbing(false)}
            onKeyDown={(e) => {
              if (e.key === "ArrowLeft") {
                e.preventDefault();
                onControl("seek_delta", { deltaMs: -10_000 });
              } else if (e.key === "ArrowRight") {
                e.preventDefault();
                onControl("seek_delta", { deltaMs: 10_000 });
              }
            }}
            className="group relative h-5 flex items-center cursor-pointer touch-none"
          >
            <div className="w-full h-1.5 rounded-full bg-white/[0.1] overflow-hidden">
              <div
                className="h-full bg-[var(--accent)] rounded-full"
                style={{ width: `${shownFraction * 100}%` }}
              />
            </div>
            <div
              className="absolute top-1/2 -translate-y-1/2 -translate-x-1/2 h-3.5 w-3.5 rounded-full bg-[var(--ink-primary)] shadow transition-transform duration-120 group-hover:scale-115"
              style={{ left: `${shownFraction * 100}%` }}
            />
          </div>
          <div className="flex items-center justify-between font-mono-num text-[11px] text-[var(--ink-secondary)]">
            <span>{formatTime(shownMs / 1000)}</span>
            <button
              type="button"
              onClick={() => setShowRemaining((v) => !v)}
              title="Toggle remaining / total duration"
              className="hover:text-[var(--ink-primary)] cursor-pointer"
            >
              {showRemaining
                ? `-${formatTime(remainingMs / 1000)}`
                : formatTime(status.durationMs / 1000)}
            </button>
          </div>
        </div>
      )}

      {/* Symmetrical Centered Primary Transport Deck (-10s · Play/Pause · +10s) */}
      <div className="py-1.5 flex items-center justify-center gap-7">
        <button
          type="button"
          aria-label="Rewind 10 seconds"
          title="Rewind 10s (←)"
          onClick={() => onControl("seek_delta", { deltaMs: -10_000 })}
          className="btn-press h-12 w-12 rounded-full bg-[var(--surface-2)] hover:bg-white/[0.09] border border-white/[0.08] text-[var(--ink-primary)] flex flex-col items-center justify-center cursor-pointer"
        >
          <RotateCcw className="h-4.5 w-4.5" />
          <span className="font-mono-num text-[9px] text-[var(--ink-secondary)] leading-none mt-0.5">
            10
          </span>
        </button>

        <button
          type="button"
          aria-label={isPlaying ? "Pause playback" : "Resume playback"}
          title={isPlaying ? "Pause (Space)" : "Play (Space)"}
          onClick={() => onControl("toggle")}
          className="btn-press h-15 w-15 rounded-full bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] flex items-center justify-center cursor-pointer shadow-lg"
        >
          {isBuffering ? (
            <Loader2 className="h-6 w-6 animate-spin" />
          ) : isPlaying ? (
            <Pause className="h-6 w-6 fill-current" />
          ) : (
            <Play className="h-6 w-6 fill-current translate-x-[1.5px]" />
          )}
        </button>

        <button
          type="button"
          aria-label="Forward 10 seconds"
          title="Forward 10s (→)"
          onClick={() => onControl("seek_delta", { deltaMs: 10_000 })}
          className="btn-press h-12 w-12 rounded-full bg-[var(--surface-2)] hover:bg-white/[0.09] border border-white/[0.08] text-[var(--ink-primary)] flex flex-col items-center justify-center cursor-pointer"
        >
          <RotateCw className="h-4.5 w-4.5" />
          <span className="font-mono-num text-[9px] text-[var(--ink-secondary)] leading-none mt-0.5">
            10
          </span>
        </button>
      </div>

      {/* Dedicated Next Episode Row */}
      {status.hasNext && (
        <button
          type="button"
          onClick={() => onControl("next")}
          className="btn-press w-full h-11 px-3.5 rounded-xl bg-[var(--surface-2)] hover:bg-white/[0.08] border border-[var(--hairline)] flex items-center gap-2.5 text-left cursor-pointer"
        >
          <SkipForward className="h-4 w-4 text-[var(--accent)] shrink-0" />
          <span className="text-[13px] font-medium text-[var(--ink-primary)] flex-1">
            Play Next Episode
          </span>
          <ChevronRight className="h-4 w-4 text-[var(--ink-muted)] shrink-0" />
        </button>
      )}

      {/* Balanced 1x3 Stream Controls Dock */}
      <div className="grid grid-cols-3 gap-2">
        <StreamDockTile
          icon={Headphones}
          title="Audio"
          value={activeAudioLabel}
          highlighted={false}
          enabled={audioEnabled}
          onClick={() => onOpenTrackTab("audio")}
        />
        <StreamDockTile
          icon={Captions}
          title="Subtitles"
          value={subsEnabled ? activeSubLabel : "None"}
          highlighted={subsEnabled && Boolean(status.activeSubtitleId)}
          enabled={subsEnabled}
          onClick={() => onOpenTrackTab("subtitles")}
        />
        <StreamDockTile
          icon={SlidersHorizontal}
          title="Quality"
          value={activeQualityLabel}
          highlighted={status.maxHeight > 0}
          enabled={true}
          onClick={() => onOpenTrackTab("quality")}
        />
      </div>
    </div>
  );
}

function StreamDockTile({
  icon: Icon,
  title,
  value,
  highlighted,
  enabled,
  onClick,
}: {
  icon: typeof Headphones;
  title: string;
  value: string;
  highlighted: boolean;
  enabled: boolean;
  onClick: () => void;
}) {
  return (
    <button
      type="button"
      disabled={!enabled}
      onClick={onClick}
      className={`btn-press rounded-xl border px-2.5 py-2.5 text-left space-y-1 transition-colors ${
        enabled
          ? highlighted
            ? "bg-[var(--accent)]/10 border-[var(--accent)]/35 hover:bg-[var(--accent)]/15 cursor-pointer"
            : "bg-[var(--surface-2)] border-[var(--hairline)] hover:bg-white/[0.08] cursor-pointer"
          : "bg-[var(--surface-2)]/50 border-white/[0.05] opacity-45 cursor-not-allowed"
      }`}
    >
      <div className="flex items-center gap-1.5 text-[11px] text-[var(--ink-secondary)]">
        <Icon
          className={`h-3.5 w-3.5 shrink-0 ${
            highlighted ? "text-[var(--accent)]" : "text-[var(--ink-secondary)]"
          }`}
        />
        <span className="truncate">{title}</span>
      </div>
      <div className="text-[13px] font-medium text-[var(--ink-primary)] truncate">
        {value}
      </div>
    </button>
  );
}

/* ─────────────────────────────────────────────────────────────────────────── */
/*  2. PLAYBACK OPTIONS SUB-VIEW (AUDIO / SUBTITLES / QUALITY)                 */
/* ─────────────────────────────────────────────────────────────────────────── */

function TrackPickerView({
  initialTab,
  status,
  onBack,
  onSelectAudio,
  onSelectSubtitle,
  onSelectQuality,
}: {
  initialTab: TrackTab;
  status: CastPlaybackStatus;
  onBack: () => void;
  onSelectAudio: (id: string) => void;
  onSelectSubtitle: (id: string) => void;
  onSelectQuality: (height: number) => void;
}) {
  const [tab, setTab] = useState<TrackTab>(initialTab);

  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between gap-2">
        <button
          type="button"
          onClick={onBack}
          className="btn-press inline-flex items-center gap-1.5 text-[13px] font-medium text-[#d4d4dc] hover:text-white cursor-pointer"
        >
          <ArrowLeft className="h-4 w-4" />
          <span>Playback Options</span>
        </button>
        <button
          type="button"
          onClick={onBack}
          className="btn-press px-2 py-1 rounded text-[13px] font-medium text-[var(--accent)] hover:bg-[var(--accent)]/10 cursor-pointer"
        >
          Done
        </button>
      </div>

      {/* 3-segment switcher */}
      <div className="grid grid-cols-3 gap-1 p-1 rounded-xl bg-[var(--rail)] border border-[var(--hairline)]">
        {(
          [
            ["audio", "Audio"],
            ["subtitles", "Subtitles"],
            ["quality", "Quality"],
          ] as const
        ).map(([id, label]) => (
          <button
            key={id}
            type="button"
            onClick={() => setTab(id)}
            className={`btn-press h-8 rounded-lg text-[12px] font-medium cursor-pointer ${
              tab === id
                ? "bg-white/[0.1] text-[var(--ink-primary)]"
                : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
            }`}
          >
            {label}
          </button>
        ))}
      </div>

      <div className="space-y-1.5">
        {tab === "audio" ? (
          status.audioTracks.length === 0 ? (
            <p className="text-[13px] text-[var(--ink-muted)] py-3">
              No alternate audio tracks available.
            </p>
          ) : (
            status.audioTracks.map((t) => (
              <TrackOptionRow
                key={t.id}
                label={t.label}
                selected={t.selected}
                onClick={() => onSelectAudio(t.id)}
              />
            ))
          )
        ) : tab === "subtitles" ? (
          status.subtitleTracks.length === 0 ? (
            <p className="text-[13px] text-[var(--ink-muted)] py-3">
              No subtitles available for this title.
            </p>
          ) : (
            <>
              <TrackOptionRow
                label="Off"
                selected={!status.activeSubtitleId}
                onClick={() => onSelectSubtitle("off")}
              />
              {status.subtitleTracks.map((sub) => (
                <TrackOptionRow
                  key={sub.id}
                  label={sub.label}
                  selected={sub.id === status.activeSubtitleId}
                  onClick={() => onSelectSubtitle(sub.id)}
                />
              ))}
            </>
          )
        ) : (
          QUALITY_OPTIONS.map((q) => (
            <TrackOptionRow
              key={q.height}
              label={q.label}
              selected={status.maxHeight === q.height}
              onClick={() => onSelectQuality(q.height)}
            />
          ))
        )}
      </div>
    </div>
  );
}

function TrackOptionRow({
  label,
  selected,
  onClick,
}: {
  label: string;
  selected: boolean;
  onClick: () => void;
}) {
  return (
    <button
      type="button"
      onClick={onClick}
      className={`btn-press w-full px-3.5 py-2.5 rounded-xl border flex items-center justify-between gap-3 text-left cursor-pointer ${
        selected
          ? "bg-[var(--accent)]/10 border-[var(--accent)]/40 text-[var(--ink-primary)]"
          : "bg-[var(--surface-2)] border-white/[0.06] text-[#d4d4dc] hover:bg-white/[0.07]"
      }`}
    >
      <span className="text-[13px] font-medium truncate">{label}</span>
      {selected && <Check className="h-4 w-4 text-[var(--accent)] shrink-0" />}
    </button>
  );
}

/* ─────────────────────────────────────────────────────────────────────────── */
/*  3. DEVICE PICKER VIEW (YOUR TVs + NEARBY TVs + SUBNET SCAN + MANUAL IP)    */
/* ─────────────────────────────────────────────────────────────────────────── */

interface DevicePickerViewProps {
  savedTvs: SavedTvDevice[];
  discoveredTvs: DiscoveredTv[];
  activeTv: SavedTvDevice | null;
  activeReachable: boolean;
  pendingPlay: CastPlayRequest | null;
  isScanning: boolean;
  subnetScanProgress: number | null;
  lastSubnetScanFound: number | null;
  onOpenRemote: () => void;
  onRefreshDiscovery: () => void;
  onSelectSavedTv: (tv: SavedTvDevice) => void;
  onDisconnectActive: () => void;
  onForgetTv: (deviceId: string) => void;
  onSelectUnpaired: (tv: DiscoveredTv) => void;
  onStartSubnetScan: () => void;
  onStopSubnetScan: () => void;
  onOpenManual: () => void;
}

function DevicePickerView({
  savedTvs,
  discoveredTvs,
  activeTv,
  activeReachable,
  pendingPlay,
  isScanning,
  subnetScanProgress,
  lastSubnetScanFound,
  onOpenRemote,
  onRefreshDiscovery,
  onSelectSavedTv,
  onDisconnectActive,
  onForgetTv,
  onSelectUnpaired,
  onStartSubnetScan,
  onStopSubnetScan,
  onOpenManual,
}: DevicePickerViewProps) {
  const savedIds = useMemo(
    () => new Set(savedTvs.map((t) => t.deviceId)),
    [savedTvs],
  );
  const discoveredIds = useMemo(
    () => new Set(discoveredTvs.map((t) => t.deviceId)),
    [discoveredTvs],
  );
  const unpairedDiscovered = useMemo(
    () => discoveredTvs.filter((d) => !savedIds.has(d.deviceId)),
    [discoveredTvs, savedIds],
  );

  const isSubnetScanning = subnetScanProgress !== null;
  const [confirmForgetId, setConfirmForgetId] = useState<string | null>(null);

  return (
    <div className="space-y-5">
      {/* Header */}
      <div className="flex items-center justify-between gap-2">
        <div className="flex items-center gap-2 min-w-0">
          {activeTv && !pendingPlay && (
            <button
              type="button"
              onClick={onOpenRemote}
              aria-label="Back to remote"
              className="btn-press h-7.5 w-7.5 rounded-lg hover:bg-white/[0.08] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] flex items-center justify-center cursor-pointer"
            >
              <ArrowLeft className="h-4 w-4" />
            </button>
          )}
          <div className="min-w-0">
            <h2 className="font-display text-[17px] font-semibold text-[var(--ink-primary)] truncate">
              {pendingPlay ? "Choose a TV to play on" : activeTv ? "Switch TV" : "Connect to your TV"}
            </h2>
            {pendingPlay ? (
              <p className="text-[12px] text-[var(--accent)] truncate mt-0.5">
                {pendingPlay.title}
                {pendingPlay.isSeries && pendingPlay.episodeNum > 0
                  ? ` · S${pendingPlay.seasonNum || 1} E${pendingPlay.episodeNum}`
                  : ""}
              </p>
            ) : (
              <p className="text-[12px] text-[var(--ink-secondary)] mt-0.5">
                Watch Mirror on your big screen over Wi-Fi.
              </p>
            )}
          </div>
        </div>
        <button
          type="button"
          onClick={onRefreshDiscovery}
          title="Refresh nearby TVs"
          className="btn-press h-8 px-2.5 rounded-lg bg-[var(--surface-2)] hover:bg-white/[0.09] border border-[var(--hairline)] text-[12px] text-[#d4d4dc] inline-flex items-center gap-1.5 cursor-pointer shrink-0"
        >
          <RefreshCw className={`h-3.5 w-3.5 ${isScanning ? "animate-spin text-[var(--accent)]" : ""}`} />
          <span>Refresh</span>
        </button>
      </div>

      {/* Saved TVs */}
      {savedTvs.length > 0 && (
        <section className="space-y-2">
          <div className="text-[12px] font-medium text-[var(--ink-secondary)]">Your paired TVs</div>
          <div className="rounded-xl bg-[var(--surface-2)] border border-[var(--hairline)] divide-y divide-white/[0.06] overflow-hidden">
            {savedTvs.map((tv) => {
              const isActive = activeTv?.deviceId === tv.deviceId;
              const isOnline = (isActive && activeReachable) || discoveredIds.has(tv.deviceId);
              const displayName = friendlyTvName(tv.name);
              return (
                <div
                  key={tv.deviceId}
                  className="px-3.5 py-3 flex items-center gap-2.5 hover:bg-white/[0.025] transition-colors"
                >
                  <button
                    type="button"
                    onClick={() => onSelectSavedTv(tv)}
                    className="flex-1 min-w-0 flex items-center gap-3 text-left cursor-pointer"
                  >
                    <div
                      className={`h-9.5 w-9.5 rounded-xl flex items-center justify-center shrink-0 ${
                        isActive
                          ? "bg-[var(--accent)]/15 text-[var(--accent)]"
                          : "bg-white/[0.05] text-[var(--ink-secondary)]"
                      }`}
                    >
                      <Tv className="h-4.5 w-4.5" />
                    </div>
                    <div className="min-w-0 flex-1">
                      <div className="flex items-center gap-2">
                        <span className="text-[14px] font-medium text-[var(--ink-primary)] truncate">
                          {displayName}
                        </span>
                        {isActive && (
                          <span className="px-1.5 py-0.5 rounded bg-[var(--accent)]/15 text-[var(--accent)] text-[10px] font-medium shrink-0">
                            {activeReachable ? "Connected" : "Selected"}
                          </span>
                        )}
                      </div>
                      <div className="flex items-center gap-1.5 text-[12px] text-[var(--ink-muted)] mt-0.5">
                        <span
                          className={`h-1.5 w-1.5 rounded-full shrink-0 ${
                            isOnline ? "bg-emerald-400" : "bg-[var(--ink-muted)]"
                          }`}
                        />
                        <span className="truncate">
                          {isOnline
                            ? isActive
                              ? "Ready to play"
                              : "Online · Tap to switch"
                            : "Offline · Turn on TV to connect"}
                        </span>
                      </div>
                    </div>
                  </button>

                  {confirmForgetId === tv.deviceId ? (
                    <div className="flex items-center gap-1 shrink-0">
                      <button
                        type="button"
                        onClick={() => {
                          setConfirmForgetId(null);
                          onForgetTv(tv.deviceId);
                        }}
                        className="btn-press h-7 px-2 rounded-md bg-rose-500/20 hover:bg-rose-500/30 border border-rose-500/35 text-[11px] font-medium text-rose-200 cursor-pointer"
                      >
                        Remove
                      </button>
                      <button
                        type="button"
                        onClick={() => setConfirmForgetId(null)}
                        className="btn-press h-7 px-2 rounded-md hover:bg-white/[0.08] text-[11px] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] cursor-pointer"
                      >
                        Cancel
                      </button>
                    </div>
                  ) : (
                    <>
                      {isActive && (
                        <button
                          type="button"
                          title="Disconnect"
                          aria-label={`Disconnect ${displayName}`}
                          onClick={onDisconnectActive}
                          className="btn-press h-7.5 w-7.5 rounded-lg hover:bg-white/[0.08] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] flex items-center justify-center cursor-pointer shrink-0"
                        >
                          <Unlink className="h-3.5 w-3.5" />
                        </button>
                      )}
                      <button
                        type="button"
                        title="Remove saved TV"
                        aria-label={`Remove ${displayName}`}
                        onClick={() => setConfirmForgetId(tv.deviceId)}
                        className="btn-press h-7.5 w-7.5 rounded-lg hover:bg-rose-500/15 text-[var(--ink-muted)] hover:text-rose-300 flex items-center justify-center cursor-pointer shrink-0"
                      >
                        <Trash2 className="h-3.5 w-3.5" />
                      </button>
                    </>
                  )}
                </div>
              );
            })}
          </div>
        </section>
      )}

      {/* Nearby Unpaired TVs */}
      <section className="space-y-2.5">
        <div className="flex items-center justify-between">
          <span className="text-[12px] font-medium text-[var(--ink-secondary)]">
            Found on your Wi-Fi
          </span>
          {isScanning && (
            <span className="inline-flex items-center gap-1.5 text-[11px] text-[var(--ink-secondary)]">
              <span className="h-1.5 w-1.5 rounded-full bg-[var(--accent)] animate-pulse" />
              <span>Looking for TVs…</span>
            </span>
          )}
        </div>

        {unpairedDiscovered.length > 0 ? (
          <div className="rounded-xl bg-[var(--surface-2)] border border-[var(--accent)]/25 divide-y divide-white/[0.06] overflow-hidden">
            {unpairedDiscovered.map((tv) => {
              const displayName = friendlyTvName(tv.name);
              return (
                <button
                  key={`${tv.deviceId}-${tv.host}:${tv.port}`}
                  type="button"
                  onClick={() => onSelectUnpaired(tv)}
                  className="btn-press w-full px-3.5 py-3.5 flex items-center gap-3 text-left hover:bg-white/[0.04] cursor-pointer transition-colors"
                >
                  <div className="h-10 w-10 rounded-xl bg-[var(--accent)]/15 text-[var(--accent)] flex items-center justify-center shrink-0">
                    <Tv className="h-4.5 w-4.5" />
                  </div>
                  <div className="min-w-0 flex-1">
                    <div className="text-[14px] font-semibold text-[var(--ink-primary)] truncate">
                      {displayName}
                    </div>
                    <div className="flex items-center gap-1.5 text-[12px] text-[var(--ink-secondary)] mt-0.5">
                      <Wifi className="h-3 w-3 text-emerald-400 shrink-0" />
                      <span className="truncate">Ready to connect · {tv.host}</span>
                    </div>
                  </div>
                  <span className="px-3 py-1.5 rounded-lg bg-[var(--ink-primary)] text-[var(--canvas)] text-[12px] font-semibold shrink-0">
                    Connect
                  </span>
                </button>
              );
            })}
          </div>
        ) : (
          <div className="rounded-xl bg-[var(--surface-2)]/80 border border-[var(--hairline)] p-4 space-y-3">
            <div className="flex items-center gap-2.5">
              <div className="h-8 w-8 rounded-lg bg-[var(--accent)]/12 text-[var(--accent)] flex items-center justify-center shrink-0">
                <Wifi className="h-4 w-4" />
              </div>
              <div className="text-[13px] font-medium text-[var(--ink-primary)]">
                How to connect your TV
              </div>
            </div>
            <ol className="space-y-2.5 text-[13px] text-[var(--ink-secondary)]">
              <li className="flex items-start gap-2.5">
                <span className="h-5 w-5 rounded-full bg-[var(--accent)]/15 text-[var(--accent)] font-mono-num text-[11px] font-semibold flex items-center justify-center shrink-0 mt-0.5">
                  1
                </span>
                <span>
                  Open <span className="text-[var(--ink-primary)] font-medium">Mirror TV</span> on your television.
                </span>
              </li>
              <li className="flex items-start gap-2.5">
                <span className="h-5 w-5 rounded-full bg-[var(--accent)]/15 text-[var(--accent)] font-mono-num text-[11px] font-semibold flex items-center justify-center shrink-0 mt-0.5">
                  2
                </span>
                <span>
                  Make sure your TV and computer are on the <span className="text-[var(--ink-primary)] font-medium">same Wi-Fi</span>.
                </span>
              </li>
              <li className="flex items-start gap-2.5">
                <span className="h-5 w-5 rounded-full bg-[var(--accent)]/15 text-[var(--accent)] font-mono-num text-[11px] font-semibold flex items-center justify-center shrink-0 mt-0.5">
                  3
                </span>
                <span>
                  Your TV will appear here automatically — click <span className="text-[var(--ink-primary)] font-medium">Connect</span> and enter the 4-digit code.
                </span>
              </li>
            </ol>
          </div>
        )}
      </section>

      {/* Deep Wi-Fi search progress bar */}
      {isSubnetScanning && (
        <div className="rounded-xl bg-[var(--surface-2)] border border-white/[0.08] p-3.5 space-y-2">
          <div className="flex items-center justify-between text-[12px]">
            <span className="text-[var(--ink-primary)] font-medium">Searching your Wi-Fi…</span>
            <span className="font-mono-num text-[var(--ink-secondary)]">
              {Math.round((subnetScanProgress ?? 0) * 100)}%
            </span>
          </div>
          <div className="h-1.5 rounded-full bg-white/[0.08] overflow-hidden">
            <div
              className="h-full bg-[var(--accent)] origin-left transition-transform motion-reduce:transition-none duration-150"
              style={{ transform: `scaleX(${Math.max(0.04, subnetScanProgress ?? 0)})` }}
            />
          </div>
          <div className="flex justify-end">
            <button
              type="button"
              onClick={onStopSubnetScan}
              className="text-[12px] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] cursor-pointer"
            >
              Cancel search
            </button>
          </div>
        </div>
      )}

      {!isSubnetScanning && lastSubnetScanFound !== null && (
        <div className="rounded-lg bg-white/[0.03] border border-white/[0.06] px-3 py-2 text-[12px] text-[var(--ink-secondary)]">
          {lastSubnetScanFound === 0
            ? "Didn't spot your TV automatically. Try entering the TV address shown on your TV screen below."
            : `Found ${lastSubnetScanFound} ${lastSubnetScanFound === 1 ? "TV" : "TVs"} on your Wi-Fi.`}
        </div>
      )}

      {/* Balanced 2-button fallback row */}
      <div className="space-y-2 pt-1">
        <div className="text-[11px] text-[var(--ink-muted)]">
          Don&apos;t see your TV?
        </div>
        <div className="grid grid-cols-2 gap-2.5">
          <button
            type="button"
            onClick={isSubnetScanning ? onStopSubnetScan : onStartSubnetScan}
            className="btn-press h-9.5 px-3 rounded-xl bg-[var(--surface-2)] hover:bg-white/[0.09] border border-white/[0.08] text-[13px] font-medium text-[var(--ink-primary)] inline-flex items-center justify-center gap-1.5 cursor-pointer"
          >
            <Radar className={`h-3.5 w-3.5 ${isSubnetScanning ? "animate-pulse text-[var(--accent)]" : "text-[var(--ink-secondary)]"}`} />
            <span>{isSubnetScanning ? "Stop search" : "Search Wi-Fi"}</span>
          </button>

          <button
            type="button"
            onClick={onOpenManual}
            className="btn-press h-9.5 px-3 rounded-xl bg-[var(--surface-2)] hover:bg-white/[0.09] border border-white/[0.08] text-[13px] font-medium text-[var(--ink-primary)] inline-flex items-center justify-center gap-1.5 cursor-pointer"
          >
            <Globe className="h-3.5 w-3.5 text-[var(--ink-secondary)]" />
            <span>Type TV address</span>
          </button>
        </div>
      </div>
    </div>
  );
}

/* ─────────────────────────────────────────────────────────────────────────── */
/*  4. 4-DIGIT OBSIDIAN PIN ENTRY VIEW                                         */
/* ─────────────────────────────────────────────────────────────────────────── */

function PinEntryView({
  target,
  onBack,
  onPaired,
}: {
  target: DiscoveredTv;
  onBack: () => void;
  onPaired: (tv: SavedTvDevice) => void;
}) {
  const [digits, setDigits] = useState<string[]>(["", "", "", ""]);
  const [submitting, setSubmitting] = useState(false);
  const [pairedSuccess, setPairedSuccess] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [showHelp, setShowHelp] = useState(false);
  const inputsRef = useRef<(HTMLInputElement | null)[]>([]);
  const mountedRef = useRef(true);
  const displayName = friendlyTvName(target.name);

  useEffect(() => {
    mountedRef.current = true;
    inputsRef.current[0]?.focus();
    return () => {
      mountedRef.current = false;
    };
  }, []);

  const submitPin = useCallback(
    async (pinStr: string) => {
      if (pinStr.length !== 4 || submitting || pairedSuccess) return;
      setSubmitting(true);
      setError(null);
      try {
        const saved = await api.castPairTv(target.host, pinStr, target.port);
        if (!mountedRef.current) return;
        setPairedSuccess(friendlyTvName(saved.name));
        window.setTimeout(() => {
          if (mountedRef.current) onPaired(saved);
        }, 550);
      } catch (e) {
        if (!mountedRef.current) return;
        const msg = "Couldn't pair with your TV. Check the 4-digit code and try again.";
        setError(msg);
        setDigits(["", "", "", ""]);
        window.setTimeout(() => {
          if (mountedRef.current) inputsRef.current[0]?.focus();
        }, 30);
      } finally {
        if (mountedRef.current) setSubmitting(false);
      }
    },
    [target.host, target.port, submitting, pairedSuccess, onPaired],
  );

  const handleDigitChange = (idx: number, raw: string) => {
    const clean = raw.replace(/\D/g, "");
    if (!clean) {
      const next = [...digits];
      next[idx] = "";
      setDigits(next);
      return;
    }

    // Handle paste of full 4-digit PIN
    if (clean.length > 1) {
      const chars = clean.slice(0, 4).split("");
      const next = [chars[0] || "", chars[1] || "", chars[2] || "", chars[3] || ""];
      setDigits(next);
      setError(null);
      if (chars.length === 4) {
        submitPin(next.join(""));
      } else {
        inputsRef.current[Math.min(3, chars.length)]?.focus();
      }
      return;
    }

    const next = [...digits];
    next[idx] = clean;
    setDigits(next);
    setError(null);
    if (idx < 3) {
      inputsRef.current[idx + 1]?.focus();
    } else if (next.every((d) => d.length === 1)) {
      submitPin(next.join(""));
    }
  };

  const handleKeyDown = (idx: number, e: React.KeyboardEvent<HTMLInputElement>) => {
    if (e.key === "Backspace" && !digits[idx] && idx > 0) {
      e.preventDefault();
      const next = [...digits];
      next[idx - 1] = "";
      setDigits(next);
      inputsRef.current[idx - 1]?.focus();
    } else if (e.key === "ArrowLeft" && idx > 0) {
      inputsRef.current[idx - 1]?.focus();
    } else if (e.key === "ArrowRight" && idx < 3) {
      inputsRef.current[idx + 1]?.focus();
    }
  };

  const pinCode = digits.join("");

  if (pairedSuccess) {
    return (
      <div className="rounded-2xl bg-emerald-500/10 border border-emerald-500/25 px-5 py-8 text-center space-y-3">
        <div className="h-12 w-12 rounded-full bg-emerald-500/20 text-emerald-300 flex items-center justify-center mx-auto">
          <CheckCircle2 className="h-6 w-6" />
        </div>
        <div className="space-y-1">
          <h2 className="font-display text-[17px] font-semibold text-[var(--ink-primary)]">
            Connected to {pairedSuccess}
          </h2>
          <p className="text-[13px] text-emerald-200/80">
            Opening your TV remote…
          </p>
        </div>
      </div>
    );
  }

  return (
    <div className="space-y-5">
      <div className="flex items-center justify-between">
        <button
          type="button"
          onClick={onBack}
          className="btn-press inline-flex items-center gap-1.5 text-[13px] font-medium text-[#d4d4dc] hover:text-white cursor-pointer"
        >
          <ArrowLeft className="h-4 w-4" />
          <span>Back</span>
        </button>
        <span className="text-[11px] font-medium text-[var(--ink-secondary)]">
          Step 2 of 2
        </span>
      </div>

      {/* Selected TV chip */}
      <div className="rounded-xl bg-[var(--surface-2)] border border-[var(--hairline)] px-3.5 py-2.5 flex items-center gap-3">
        <div className="h-9 w-9 rounded-lg bg-[var(--accent)]/15 text-[var(--accent)] flex items-center justify-center shrink-0">
          <Tv className="h-4 w-4" />
        </div>
        <div className="min-w-0 flex-1">
          <div className="text-[13px] font-semibold text-[var(--ink-primary)] truncate">
            {displayName}
          </div>
          <div className="font-mono-num text-[11px] text-[var(--ink-muted)] truncate">
            {target.host}
          </div>
        </div>
      </div>

      <div className="space-y-1.5">
        <h2 className="font-display text-[18px] font-semibold text-[var(--ink-primary)]">
          Enter the 4-digit code on your TV
        </h2>
        <p className="text-[13px] text-[var(--ink-secondary)] leading-relaxed">
          On your TV, open <span className="text-[var(--ink-primary)] font-medium">Mirror TV → Connect Device</span> to see the 4 big numbers.
        </p>
      </div>

      {/* 4 Obsidian PIN cells matching Mirror TV */}
      <div className="grid grid-cols-4 gap-3 pt-1">
        {digits.map((d, idx) => (
          <input
            key={idx}
            ref={(el) => {
              inputsRef.current[idx] = el;
            }}
            type="text"
            inputMode="numeric"
            autoComplete="one-time-code"
            disabled={submitting}
            value={d}
            onChange={(e) => handleDigitChange(idx, e.target.value)}
            onKeyDown={(e) => handleKeyDown(idx, e)}
            aria-label={`Code digit ${idx + 1} of 4`}
            className={`input-shell h-16 rounded-xl text-center font-mono-num text-[28px] font-bold text-[var(--ink-primary)] outline-none transition-colors disabled:opacity-50 ${
              d ? "border-[var(--accent)]/50 bg-[var(--accent)]/[0.06]" : ""
            }`}
          />
        ))}
      </div>

      {error && (
        <div
          role="alert"
          className="rounded-xl bg-rose-500/10 border border-rose-500/25 px-3.5 py-2.5 text-[13px] text-rose-200 leading-relaxed"
        >
          {error}
        </div>
      )}

      <button
        type="button"
        disabled={submitting || pinCode.length !== 4}
        onClick={() => submitPin(pinCode)}
        className="btn-press w-full h-10.5 rounded-xl bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] text-[14px] font-semibold inline-flex items-center justify-center gap-2 cursor-pointer disabled:opacity-40"
      >
        {submitting && <Loader2 className="h-4 w-4 animate-spin" />}
        <span>{submitting ? "Connecting to TV…" : "Connect to TV"}</span>
      </button>

      {/* Collapsible friendly help for non-tech users */}
      <div className="pt-1">
        <button
          type="button"
          onClick={() => setShowHelp((v) => !v)}
          className="inline-flex items-center gap-1.5 text-[12px] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] cursor-pointer"
        >
          <HelpCircle className="h-3.5 w-3.5" />
          <span>Can&apos;t find the code or having trouble?</span>
        </button>
        {showHelp && (
          <ul className="mt-2.5 rounded-xl bg-[var(--surface-2)]/80 border border-white/[0.06] px-3.5 py-3 space-y-1.5 text-[12px] text-[var(--ink-secondary)] list-disc list-inside">
            <li>Open the cast/remote icon in the left bar of Mirror TV.</li>
            <li>Keep Mirror TV open on screen while connecting.</li>
            <li>The 4-digit code changes after every pairing — check for a new code.</li>
          </ul>
        )}
      </div>
    </div>
  );
}

/* ─────────────────────────────────────────────────────────────────────────── */
/*  5. MANUAL IP / PAIRING LINK ENTRY VIEW                                     */
/* ─────────────────────────────────────────────────────────────────────────── */

function ManualIpView({
  onBack,
  onParsedLink,
  onAlreadyPaired,
  onNeedsPin,
}: {
  onBack: () => void;
  onParsedLink: (payload: CastPairingPayload) => void;
  onAlreadyPaired: (tv: SavedTvDevice) => void;
  onNeedsPin: (tv: DiscoveredTv) => void;
}) {
  const [input, setInput] = useState("");
  const [probing, setProbing] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const mountedRef = useRef(true);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  const handlePasteClipboard = async () => {
    try {
      const text = (await navigator.clipboard.readText()).trim();
      if (text) {
        setInput(text);
        setError(null);
      }
    } catch {
      // Clipboard API unavailable or permission denied
    }
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    const trimmed = input.trim();
    if (!trimmed || probing) return;

    setProbing(true);
    setError(null);
    try {
      const lower = trimmed.toLowerCase();
      // Check if user pasted a TV pairing URL (`http://<ip>:8787/pair?pin=...`, `mirror://pair?...`, or `intent://pair?...`)
      if (
        lower.startsWith("mirror://pair") ||
        lower.startsWith("intent://pair") ||
        lower.includes("/pair?")
      ) {
        const payload = await api.castParsePairingLink(trimmed);
        if (!mountedRef.current) return;
        onParsedLink(payload);
        return;
      }

      const res = await api.castProbeTv(trimmed);
      if (!mountedRef.current) return;
      if (res.info.paired && res.savedDevice) {
        onAlreadyPaired(res.savedDevice);
      } else {
        onNeedsPin({
          deviceId: res.info.deviceId || `${res.host}:${res.port}`,
          name: res.info.deviceName || "Mirror TV",
          host: res.host,
          port: res.port,
          protocolVersion: res.info.protocolVersion,
          isManual: true,
        });
      }
    } catch (err) {
      if (!mountedRef.current) return;
      setError(
        "Couldn't find Mirror TV at that address. Check the number on your TV screen and try again.",
      );
    } finally {
      if (mountedRef.current) setProbing(false);
    }
  };

  return (
    <form onSubmit={handleSubmit} className="space-y-4">
      <div className="flex items-center justify-between">
        <button
          type="button"
          onClick={onBack}
          className="btn-press inline-flex items-center gap-1.5 text-[13px] font-medium text-[#d4d4dc] hover:text-white cursor-pointer"
        >
          <ArrowLeft className="h-4 w-4" />
          <span>Back</span>
        </button>
        <span className="text-[11px] font-medium text-[var(--ink-secondary)]">
          Step 1 of 2
        </span>
      </div>

      <div className="space-y-1.5">
        <h2 className="font-display text-[18px] font-semibold text-[var(--ink-primary)]">
          Type your TV&apos;s address
        </h2>
        <p className="text-[13px] text-[var(--ink-secondary)] leading-relaxed">
          On your TV, open <span className="text-[var(--ink-primary)] font-medium">Mirror TV → Connect Device</span> and type the address shown below the QR code.
        </p>
      </div>

      <div className="space-y-1.5">
        <label htmlFor="tv-address-input" className="block text-[12px] font-medium text-[var(--ink-secondary)]">
          TV address or pairing link
        </label>
        <div className="flex items-center gap-2">
          <input
            id="tv-address-input"
            type="text"
            autoFocus
            value={input}
            onChange={(e) => {
              setInput(e.target.value);
              setError(null);
            }}
            placeholder="e.g. 192.168.1.42"
            className="input-shell flex-1 min-w-0 h-10.5 px-3.5 rounded-xl font-mono-num text-[14px] text-[var(--ink-primary)] placeholder:text-[var(--ink-muted)] outline-none"
          />
          <button
            type="button"
            onClick={handlePasteClipboard}
            className="btn-press h-10.5 px-3 rounded-xl bg-[var(--surface-2)] hover:bg-white/[0.09] border border-white/[0.08] text-[12px] font-medium text-[#d4d4dc] hover:text-[var(--ink-primary)] inline-flex items-center gap-1.5 shrink-0 cursor-pointer"
          >
            <ClipboardPaste className="h-3.5 w-3.5" />
            <span>Paste</span>
          </button>
        </div>
        <p className="text-[12px] text-[var(--ink-muted)]">
          You don&apos;t need to type <span className="font-mono-num text-[var(--ink-secondary)]">:8787</span> — we add it automatically.
        </p>
      </div>

      {error && (
        <div
          role="alert"
          className="rounded-xl bg-rose-500/10 border border-rose-500/25 px-3.5 py-2.5 text-[13px] text-rose-200 leading-relaxed"
        >
          {error}
        </div>
      )}

      <button
        type="submit"
        disabled={probing || !input.trim()}
        className="btn-press w-full h-10.5 rounded-xl bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] text-[14px] font-semibold inline-flex items-center justify-center gap-2 cursor-pointer disabled:opacity-40"
      >
        {probing && <Loader2 className="h-4 w-4 animate-spin" />}
        <span>{probing ? "Finding your TV…" : "Next"}</span>
      </button>
    </form>
  );
}

/* ─────────────────────────────────────────────────────────────────────────── */
/*  6. 1-TAP PAIRING LINK CONFIRMATION VIEW                                    */
/* ─────────────────────────────────────────────────────────────────────────── */

function LinkConfirmView({
  payload,
  onCancel,
  onPaired,
}: {
  payload: CastPairingPayload;
  onCancel: () => void;
  onPaired: (tv: SavedTvDevice) => void;
}) {
  const [pin, setPin] = useState(payload.pin);
  const [pairing, setPairing] = useState(false);
  const [pairedSuccess, setPairedSuccess] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const mountedRef = useRef(true);
  const displayName = friendlyTvName(payload.deviceName);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  const handleConfirm = async () => {
    if (pairing || pairedSuccess) return;
    setPairing(true);
    setError(null);
    try {
      const saved = await api.castPairFromPayload(payload, pin.trim() || undefined);
      if (!mountedRef.current) return;
      setPairedSuccess(friendlyTvName(saved.name));
      window.setTimeout(() => {
        if (mountedRef.current) onPaired(saved);
      }, 550);
    } catch (e) {
      if (!mountedRef.current) return;
      setError("Couldn't pair with your TV. Please check the code and try again.");
    } finally {
      if (mountedRef.current) setPairing(false);
    }
  };

  if (pairedSuccess) {
    return (
      <div className="rounded-2xl bg-emerald-500/10 border border-emerald-500/25 px-5 py-8 text-center space-y-3">
        <div className="h-12 w-12 rounded-full bg-emerald-500/20 text-emerald-300 flex items-center justify-center mx-auto">
          <CheckCircle2 className="h-6 w-6" />
        </div>
        <div className="space-y-1">
          <h2 className="font-display text-[17px] font-semibold text-[var(--ink-primary)]">
            Connected to {pairedSuccess}
          </h2>
          <p className="text-[13px] text-emerald-200/80">
            Opening your TV remote…
          </p>
        </div>
      </div>
    );
  }

  return (
    <div className="space-y-4">
      <div className="space-y-1">
        <h2 className="font-display text-[18px] font-semibold text-[var(--ink-primary)]">
          Confirm your TV
        </h2>
        <p className="text-[13px] text-[var(--ink-secondary)]">
          Make sure this matches the TV in front of you, then click Connect.
        </p>
      </div>

      <div className="rounded-xl bg-[var(--surface-2)] border border-white/[0.08] p-4 space-y-3.5">
        <div className="flex items-center gap-3">
          <div className="h-10 w-10 rounded-xl bg-[var(--accent)]/15 flex items-center justify-center shrink-0">
            <Tv className="h-5 w-5 text-[var(--accent)]" />
          </div>
          <div className="min-w-0">
            <div className="font-display text-[15px] font-semibold text-[var(--ink-primary)] truncate">
              {displayName}
            </div>
            <div className="font-mono-num text-[12px] text-[var(--ink-secondary)] truncate">
              {payload.hosts[0]}
              {payload.hosts.length > 1 ? ` · +${payload.hosts.length - 1} backup` : ""}
            </div>
          </div>
        </div>

        <div className="space-y-1.5">
          <label htmlFor="confirm-tv-pin" className="block text-[12px] font-medium text-[var(--ink-secondary)]">
            4-digit TV code
          </label>
          <input
            id="confirm-tv-pin"
            type="text"
            inputMode="numeric"
            maxLength={4}
            value={pin}
            onChange={(e) => {
              setPin(e.target.value.replace(/\D/g, "").slice(0, 4));
              setError(null);
            }}
            placeholder="0000"
            className="input-shell w-full h-12 px-3 rounded-xl font-mono-num text-[22px] font-bold tracking-[0.35em] text-center text-[var(--ink-primary)] outline-none"
          />
        </div>
      </div>

      {error && (
        <div
          role="alert"
          className="rounded-xl bg-rose-500/10 border border-rose-500/25 px-3.5 py-2.5 text-[13px] text-rose-200 leading-relaxed"
        >
          {error}
        </div>
      )}

      <div className="grid grid-cols-2 gap-2.5">
        <button
          type="button"
          disabled={pairing}
          onClick={onCancel}
          className="btn-press h-10 rounded-xl bg-white/[0.06] hover:bg-white/[0.1] text-[13px] font-medium text-[#d4d4dc] cursor-pointer"
        >
          Cancel
        </button>
        <button
          type="button"
          disabled={pairing}
          onClick={handleConfirm}
          className="btn-press h-10 rounded-xl bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] text-[13px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer disabled:opacity-45"
        >
          {pairing && <Loader2 className="h-4 w-4 animate-spin" />}
          <span>{pairing ? "Connecting…" : "Connect to TV"}</span>
        </button>
      </div>
    </div>
  );
}
