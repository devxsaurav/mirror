import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { listen } from "@tauri-apps/api/event";
import { getCurrentWindow } from "@tauri-apps/api/window";
import {
  useAuthStore,
  useCastStore,
  useCatalogStore,
  useLibraryStore,
  useSettingsStore,
} from "@mirror/client";
import { SplashScreen } from "@mirror/ui";
import { api } from "../api";
import { reloadDiscordSettings } from "../discord";
import { applySystemTheme } from "../hooks/useDesktopShell";
import { profileApi, profileError, type Profile, type ProfileState } from "./commands";
import { ViewerContext, type Viewer } from "./context";
import { PinScreen } from "./PinScreen";
import { ProfileEditor } from "./ProfileEditor";
import { ProfilePicker } from "./ProfilePicker";
import { endViewerSession, scopeStorage, startViewerSession } from "./session";
import { primaryButton } from "./ui";

type Screen =
  | { kind: "loading" }
  | { kind: "failed"; message: string }
  | { kind: "picker" }
  | { kind: "pin"; id: string }
  | { kind: "app"; id: string; session: number };

/** Drops everything the shared stores hold about the outgoing viewer. */
function clearPersonalState() {
  useLibraryStore.getState().reset();
  useCatalogStore.getState().reset();
  useCastStore.getState().reset();
  useAuthStore.getState().closeOtp();
  useSettingsStore.setState({ settings: null });
  api.resetPrefetchCache();
}

/**
 * Owns who is watching. The app is mounted once per viewer session, so switching
 * discards its navigation, detail, toasts, undo and pending retries with it.
 */
export function ProfileGate({ children }: { children: ReactNode }) {
  const [screen, setScreen] = useState<Screen>({ kind: "loading" });
  const [data, setData] = useState<ProfileState | null>(null);
  const [locking, setLocking] = useState(false);
  const [veiled, setVeiled] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [editing, setEditing] = useState<{ profile: Profile | null } | null>(null);
  const flushRef = useRef<(() => Promise<void>) | null>(null);
  const playbackActive = useRef(false);
  const sessions = useRef(0);
  const activeId = screen.kind === "app" ? screen.id : null;
  const profiles = data?.profiles ?? [];
  const active = profiles.find((p) => p.id === activeId) ?? null;

  const reload = useCallback(async () => {
    const next = await profileApi.state();
    setData(next);
    return next;
  }, []);

  /** Call once the backend has unlocked `id`. */
  const enter = useCallback(
    async (id: string) => {
      clearPersonalState();
      const verified = await reload();
      if (verified.activeProfileId !== id) throw new Error("Profile session changed");
      scopeStorage(id, verified.profiles[0]?.id);
      reloadDiscordSettings();
      startViewerSession(id, await profileApi.beginPlayback());
      // Load this viewer's settings before the first frame of their library.
      await api
        .getBootstrap()
        .then((info) => useSettingsStore.getState().applyBootstrap(info))
        .catch(() => {});
      setError(null);
      setScreen({ kind: "app", id, session: ++sessions.current });
    },
    [reload],
  );

  const start = useCallback(async () => {
    setScreen({ kind: "loading" });
    try {
      const next = await reload();
      const only = next.profiles.length === 1 ? next.profiles[0] : null;
      if (only && !only.locked) {
        await profileApi.unlock(only.id, null);
        await enter(only.id);
        return;
      }
      await profileApi.lock();
      setScreen(only ? { kind: "pin", id: only.id } : { kind: "picker" });
    } catch (e) {
      setScreen({ kind: "failed", message: profileError(e) });
    }
  }, [enter, reload]);

  const started = useRef(false);
  useEffect(() => {
    if (started.current) return;
    started.current = true;
    api.getSystemTheme().then(applySystemTheme).catch(() => {});
    void start();
  }, [start]);

  const leave = useCallback(
    async (next: Screen) => {
      // Cover the library before anything asynchronous happens.
      const pending = flushRef.current?.();
      setLocking(true);
      setEditing(null);
      setVeiled(false);
      setScreen(next);
      playbackActive.current = false;
      await pending;
      endViewerSession();
      await api.stopMpv().catch(() => {});
      await api.clearOsMedia().catch(() => {});
      clearPersonalState();
      await profileApi.lock().catch(() => {});
      await reload().catch(() => {});
      setLocking(false);
    },
    [reload],
  );

  // Relock a locked profile after five minutes minimised or hidden.
  const lockedId = active?.locked ? active.id : null;
  useEffect(() => {
    if (!activeId) return;
    let away = false;
    let disposed = false;
    const win = getCurrentWindow();
    const goAway = () => {
      if (away) return;
      away = true;
      if (lockedId && !playbackActive.current) setVeiled(true);
      void profileApi.backgrounded().catch(() => {});
    };
    const comeBack = async () => {
      if (!away) return;
      away = false;
      const relock = await profileApi.foregrounded(playbackActive.current).catch(() => !!lockedId);
      if (disposed) return;
      if (relock && lockedId) void leave({ kind: "pin", id: lockedId });
      else setVeiled(false);
    };
    const visibility = () => (document.hidden ? goAway() : void comeBack());
    document.addEventListener("visibilitychange", visibility);
    const hidden = listen("window-hidden", goAway);
    const focus = win.onFocusChanged(async ({ payload: focused }) => {
      if (focused) void comeBack();
      else if (await win.isMinimized().catch(() => false)) goAway();
    });
    return () => {
      disposed = true;
      document.removeEventListener("visibilitychange", visibility);
      void hidden.then((stop) => stop());
      void focus.then((stop) => stop());
    };
  }, [activeId, lockedId, leave]);

  const viewer = useMemo<Viewer>(
    () => ({
      active,
      profiles: data?.profiles ?? [],
      registerFlush: (flush) => {
        flushRef.current = flush;
        return () => { if (flushRef.current === flush) flushRef.current = null; };
      },
      switchProfile: () => void leave({ kind: "picker" }),
      editProfile: () => setEditing({ profile: active }),
      setPlaybackActive: (value) => {
        playbackActive.current = value;
      },
    }),
    [active, data, leave],
  );

  const select = async (profile: Profile) => {
    if (locking) return;
    setError(null);
    if (profile.locked) return setScreen({ kind: "pin", id: profile.id });
    setLocking(true);
    try {
      await profileApi.unlock(profile.id, null);
      await enter(profile.id);
    } catch (e) {
      setError(profileError(e));
      await reload().catch(() => {});
    } finally {
      setLocking(false);
    }
  };

  const pinProfile = screen.kind === "pin" ? profiles.find((p) => p.id === screen.id) : undefined;

  return (
    <ViewerContext.Provider value={viewer}>
      <SplashScreen ready={screen.kind !== "loading"} status="Starting cinema engine…" />

      {screen.kind === "app" && (
        <div key={screen.session} className="profile-reveal h-full" inert={veiled || undefined}>
          {children}
        </div>
      )}
      {veiled && <div className="fixed inset-0 z-[90] bg-[var(--canvas)]" />}

      {(screen.kind === "picker" || screen.kind === "pin" || screen.kind === "failed") && (
        <main className="flex h-full items-center justify-center overflow-y-auto bg-[var(--canvas)] p-8 text-[var(--ink-primary)]">
          <div data-tauri-drag-region className="fixed inset-x-0 top-0 h-10" aria-hidden="true" />
          {screen.kind === "failed" ? (
            <div role="alert" className="space-y-4 text-center">
              <h1 className="font-display text-[19px] font-semibold">Couldn’t open profiles</h1>
              <p className="text-[13px] text-rose-200">{screen.message}</p>
              <button type="button" onClick={() => void start()} className={primaryButton}>
                Retry
              </button>
            </div>
          ) : pinProfile ? (
            <PinScreen
              key={pinProfile.id}
              profile={pinProfile}
              onUnlocked={() => enter(pinProfile.id)}
              onBack={() => setScreen({ kind: "picker" })}
            />
          ) : (
            <ProfilePicker
              profiles={profiles}
              focusId={data?.lastProfileId ?? null}
              disabled={locking}
              error={error}
              onSelect={(profile) => void select(profile)}
              onEdit={(profile) => setEditing({ profile })}
              onAdd={() => setEditing({ profile: null })}
            />
          )}
        </main>
      )}

      {editing && (
        <ProfileEditor
          profile={editing.profile}
          profiles={profiles}
          onClose={() => setEditing(null)}
          onSaved={() => {
            setEditing(null);
            void reload().then((next) => {
              if (activeId && next.activeProfileId !== activeId) return leave({ kind: "picker" });
            }).catch((e) => setError(profileError(e)));
          }}
        />
      )}
    </ViewerContext.Provider>
  );
}
