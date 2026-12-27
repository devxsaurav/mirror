import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { flushSync } from "react-dom";
import {
  useAuthStore,
  useCatalogStore,
  useLibraryStore,
  useSettingsStore,
} from "@mirror/client";
import { listen } from "@tauri-apps/api/event";
import { profileApi, profileErrorMessage, type Profile, type ProfileState } from "./backend";
import { ProfilesContext, type ProfilesValue } from "./context";
import { PinScreen } from "./PinScreen";
import { ProfileEditor } from "./ProfileEditor";
import { ProfilePicker } from "./ProfilePicker";
import { RELOCKED_EVENT, watchVisibility } from "./relock";
import { flushSession, invalidateSession } from "./session";
import { activatePersonalData } from "./storage";
import { SwitchSheet } from "./SwitchSheet";

type View =
  | { kind: "loading" }
  | { kind: "failed"; error: string }
  | { kind: "app" }
  | { kind: "picker"; managing: boolean; error: string | null }
  | { kind: "pin"; profile: Profile; then: "enter" | "edit" }
  | { kind: "editor"; profile: Profile | null; pin: string | null };

/** Drops everything on screen or cached that belongs to one viewer. */
function clearViewerState() {
  useLibraryStore.getState().reset();
  useCatalogStore.getState().reset();
  useSettingsStore.getState().reset();
  useAuthStore.getState().closeOtp();
}

/**
 * Owns who is watching. The app below is only mounted for an unlocked profile and is rebuilt on
 * every switch, so no navigation, detail or list state carries across.
 */
export function ProfileGate({ children }: { children: ReactNode }) {
  const [state, setState] = useState<ProfileState | null>(null);
  const [view, setView] = useState<View>({ kind: "loading" });
  const [current, setCurrent] = useState<Profile | null>(null);
  const [covered, setCovered] = useState(false);
  const [sheetOpen, setSheetOpen] = useState(false);
  const [historyRequest, setHistoryRequest] = useState(0);
  const busyRef = useRef(false);

  const refresh = useCallback(async () => {
    const next = await profileApi.state();
    setState(next);
    return next;
  }, []);

  const enter = useCallback(
    async (profile: Profile) => {
      const next = await refresh();
      if (next.activeProfileId !== profile.id) throw new Error("Profile session changed");
      // Data saved before profiles existed belongs to the original, first-listed profile.
      activatePersonalData(profile.id, next.profiles[0]?.id ?? profile.id);
      clearViewerState();
      setCovered(false);
      setCurrent(next.profiles.find((p) => p.id === profile.id) ?? profile);
      setHistoryRequest(0);
      setView({ kind: "app" });
    },
    [refresh],
  );

  /** Covers personal screens, saves outgoing work, then ends the session. */
  const leave = useCallback(async (next: View) => {
    // Start the flush first: unmounting drops the registrations.
    const flushed = flushSession();
    flushSync(() => {
      setSheetOpen(false);
      setView({ kind: "loading" });
    });
    await flushed;
    invalidateSession();
    clearViewerState();
    setCurrent(null);
    await profileApi.lock().catch(() => {});
    setView(next);
  }, []);

  const unlock = useCallback(
    async (profile: Profile, pin: string | null) => {
      await profileApi.unlock(profile.id, pin);
      await enter(profile);
    },
    [enter],
  );

  const boot = useCallback(async () => {
    setView({ kind: "loading" });
    try {
      const next = await refresh();
      const active = next.profiles.find((p) => p.id === next.activeProfileId);
      if (active) await enter(active);
      else if (next.profiles.length === 1 && next.profiles[0].locked) {
        setView({ kind: "pin", profile: next.profiles[0], then: "enter" });
      } else setView({ kind: "picker", managing: false, error: null });
    } catch (err) {
      setView({ kind: "failed", error: profileErrorMessage(err) });
    }
  }, [enter, refresh]);

  useEffect(() => void boot(), [boot]);

  const choose = useCallback(
    async (profile: Profile) => {
      if (busyRef.current) return;
      busyRef.current = true;
      try {
        const target: View = profile.locked
          ? { kind: "pin", profile, then: "enter" }
          : { kind: "loading" };
        await leave(target);
        if (!profile.locked) await unlock(profile, null);
      } catch (err) {
        setView({ kind: "picker", managing: false, error: profileErrorMessage(err) });
      } finally {
        busyRef.current = false;
      }
    },
    [leave, unlock],
  );

  const lockedViewer = view.kind === "app" && Boolean(current?.locked);
  useEffect(() => {
    void profileApi.setPrivacyCover(lockedViewer).catch(() => {});
  }, [lockedViewer]);

  const relockingRef = useRef(false);
  const relock = useCallback(() => {
    if (relockingRef.current) return;
    relockingRef.current = true;
    flushSync(() => setCovered(true));
    void leave({ kind: "picker", managing: false, error: null })
      .then(boot)
      .finally(() => (relockingRef.current = false));
  }, [boot, leave]);

  const viewing = view.kind === "app";
  useEffect(() => {
    if (!viewing) return;
    // The shell can relock while the full-screen player keeps the WebView hidden.
    const off = listen(RELOCKED_EVENT, relock);
    return () => void off.then((unlisten) => unlisten()).catch(() => {});
  }, [viewing, relock]);

  useEffect(
    () =>
      watchVisibility(document, {
        locked: lockedViewer,
        setCovered: (value) => flushSync(() => setCovered(value)),
        flush: flushSession,
        foregrounded: profileApi.foregrounded,
        relock,
      }),
    [lockedViewer, relock],
  );

  const profiles = state?.profiles ?? [];
  const value = useMemo<ProfilesValue | null>(
    () =>
      current && {
        current,
        profiles: state?.profiles ?? [],
        openSwitcher: () => setSheetOpen(true),
        historyRequest,
        openManage: () => void leave({ kind: "picker", managing: true, error: null }),
      },
    [current, state, historyRequest, leave],
  );

  const picker = (managing: boolean, error: string | null = null) =>
    setView({ kind: "picker", managing, error });

  const afterEdit = async () => {
    await refresh().catch(() => {});
    picker(true);
  };

  if (view.kind === "app" && value) {
    return (
      <ProfilesContext.Provider value={value}>
        {covered && <div className="fixed inset-0 z-[9999] bg-black" aria-label="Checking profile" />}
        <div key={value.current.id} className="h-full w-full animate-profile-in">
          {children}
        </div>
        <SwitchSheet
          open={sheetOpen}
          profiles={profiles}
          currentId={value.current.id}
          onSelect={(p) => void choose(p)}
          onManage={value.openManage}
          onHistory={() => {
            setSheetOpen(false);
            setHistoryRequest((n) => n + 1);
          }}
          onClose={() => setSheetOpen(false)}
        />
      </ProfilesContext.Provider>
    );
  }

  switch (view.kind) {
    case "picker":
      return (
        <ProfilePicker
          key={String(view.managing)}
          profiles={profiles}
          lastProfileId={state?.lastProfileId ?? null}
          managing={view.managing}
          error={view.error}
          onSelect={(profile) => {
            if (!view.managing) return void choose(profile);
            setView(
              profile.locked
                ? { kind: "pin", profile, then: "edit" }
                : { kind: "editor", profile, pin: null },
            );
          }}
          onAdd={() => setView({ kind: "editor", profile: null, pin: null })}
          onToggleManage={() => picker(!view.managing)}
        />
      );
    case "pin":
      return (
        <PinScreen
          key={view.profile.id}
          profile={view.profile}
          verify={async (pin) => {
            if (view.then === "enter") return unlock(view.profile, pin);
            // Saving nothing new is how the core checks a PIN without switching to the profile.
            await profileApi.update(view.profile.id, pin, view.profile.name, view.profile.avatarId);
            setView({ kind: "editor", profile: view.profile, pin });
          }}
          onRecovered={() => {
            const profile = { ...view.profile, locked: false };
            void (view.then === "enter" ? enter(profile) : refresh().then(() => picker(true)));
          }}
          onBack={() => picker(view.then === "edit")}
        />
      );
    case "editor":
      return (
        <ProfileEditor
          profile={view.profile}
          profiles={profiles}
          currentPin={view.pin}
          onDone={() => void afterEdit()}
          onCancel={() => picker(true)}
        />
      );
    case "failed":
      return (
        <div className="profile-screen items-center justify-center gap-4 text-center">
          <p role="alert" className="text-[14px] text-[#d4d4dc]">{view.error}</p>
          <button type="button" onClick={() => void boot()} className="btn-press min-h-[44px] px-5 rounded-xl bg-[#f4f4f6] text-[#08080a] font-semibold">
            Retry
          </button>
        </div>
      );
    default:
      return <div className="profile-screen" aria-busy="true" />;
  }
}
