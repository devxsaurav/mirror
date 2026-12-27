import { useState } from "react";
import { ArrowLeft, Check, Lock } from "lucide-react";
import { profileApi, profileErrorMessage, type Profile } from "./backend";
import { Avatar } from "./Avatar";
import { PinPad } from "./PinPad";
import { AVATAR_IDS, MAX_NAME_LENGTH, nameProblem, suggestedNames, unusedAvatar } from "./names";
import { forgetPersonalData } from "./storage";

interface ProfileEditorProps {
  /** Null creates a new profile. */
  profile: Profile | null;
  profiles: Profile[];
  /** Already verified for a locked profile. */
  currentPin: string | null;
  onDone: () => void;
  onCancel: () => void;
}

type Step =
  | { kind: "form" }
  | { kind: "pin"; first: string | null; error?: string }
  | { kind: "recovery"; code: string };

const primary =
  "btn-press w-full min-h-[48px] rounded-xl bg-[#f4f4f6] text-[#08080a] text-[15px] font-semibold cursor-pointer disabled:opacity-40";
const secondary =
  "btn-press w-full min-h-[48px] rounded-xl bg-white/[0.08] text-[#f4f4f6] text-[14px] font-medium cursor-pointer disabled:opacity-40";
const field =
  "input-shell w-full min-h-[48px] rounded-xl px-3.5 text-[16px] text-[#f4f4f6] outline-none";

export function ProfileEditor({ profile, profiles, currentPin, onDone, onCancel }: ProfileEditorProps) {
  const others = profiles.filter((p) => p.id !== profile?.id);
  const taken = others.map((p) => p.name);
  const [name, setName] = useState(profile?.name ?? "");
  const [avatarId, setAvatarId] = useState(
    () => profile?.avatarId ?? unusedAvatar(others.map((p) => p.avatarId)),
  );
  const [urlOpen, setUrlOpen] = useState(false);
  const [url, setUrl] = useState("");
  const [preview, setPreview] = useState<string | null>(null);
  const [previewState, setPreviewState] = useState<"idle" | "loading" | "failed">("idle");
  const [locked, setLocked] = useState(profile?.locked ?? false);
  const [newPin, setNewPin] = useState<string | null>(null);
  const [withRecovery, setWithRecovery] = useState(true);
  const [step, setStep] = useState<Step>({ kind: "form" });
  const [deleteName, setDeleteName] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const problem = nameProblem(name, taken);
  const pinChanged = newPin !== null || (Boolean(profile?.locked) && !locked);

  const loadPreview = async () => {
    setPreviewState("loading");
    setPreview(null);
    try {
      setPreview(await profileApi.previewImage(url.trim()));
      setPreviewState("idle");
    } catch {
      setPreviewState("failed");
    }
  };

  const save = async () => {
    setSaving(true);
    setError(null);
    try {
      let recoveryCode: string | null = null;
      if (profile) {
        await profileApi.update(profile.id, currentPin, name.trim(), avatarId);
        if (pinChanged) {
          recoveryCode = await profileApi.setPin(
            profile.id,
            currentPin,
            locked ? newPin : null,
            locked && withRecovery,
          );
        }
      } else {
        const created = await profileApi.create({
          name: name.trim(),
          avatarId,
          pin: locked ? newPin : null,
          withRecoveryCode: locked && withRecovery,
        });
        recoveryCode = created.recoveryCode;
      }
      if (recoveryCode) setStep({ kind: "recovery", code: recoveryCode });
      else onDone();
    } catch (err) {
      setError(profileErrorMessage(err));
    } finally {
      setSaving(false);
    }
  };

  const remove = async () => {
    if (!profile || deleteName === null) return;
    setSaving(true);
    setError(null);
    try {
      await profileApi.remove(profile.id, deleteName, currentPin);
      forgetPersonalData(profile.id);
      onDone();
    } catch (err) {
      setError(profileErrorMessage(err));
    } finally {
      setSaving(false);
    }
  };

  if (step.kind === "recovery") {
    return (
      <div className="profile-screen animate-view justify-center items-center text-center gap-5">
        <h1 className="font-display text-[22px] font-semibold">Save your recovery code</h1>
        <p className="text-[14px] text-[#9b9ba8] max-w-[320px]">
          It unlocks this profile if you forget the PIN. It is shown only now.
        </p>
        <p className="font-mono-num text-[22px] tracking-wider select-all break-all max-w-[320px]" style={{ userSelect: "all", WebkitUserSelect: "all" }}>
          {step.code}
        </p>
        <button type="button" onClick={onDone} className={`${primary} max-w-[320px]`}>
          I saved it
        </button>
      </div>
    );
  }

  if (step.kind === "pin") {
    return (
      <div className="profile-screen animate-view justify-center items-center gap-6">
        <PinPad
          key={step.first === null ? "enter" : "confirm"}
          label={step.first === null ? "Choose a 4-digit PIN" : "Enter it again"}
          error={step.error}
          onComplete={(pin) => {
            if (step.first === null) return setStep({ kind: "pin", first: pin });
            if (pin !== step.first) {
              return setStep({ kind: "pin", first: null, error: "PINs didn't match" });
            }
            setNewPin(pin);
            setLocked(true);
            setStep({ kind: "form" });
          }}
        />
        <button type="button" onClick={() => setStep({ kind: "form" })} className="min-h-[44px] px-6 text-[14px] text-[#9b9ba8]">
          Cancel
        </button>
      </div>
    );
  }

  return (
    <div className="profile-screen animate-view">
      <div className="flex items-center gap-2 shrink-0">
        <button type="button" onClick={onCancel} aria-label="Go back" className="btn-press h-11 w-11 -ml-2.5 flex items-center justify-center rounded-xl">
          <ArrowLeft className="h-5 w-5" aria-hidden="true" />
        </button>
        <h1 className="font-display text-[18px] font-semibold">{profile ? "Edit profile" : "Add profile"}</h1>
      </div>

      <form
        className="space-y-6 pt-4 pb-6 w-full max-w-[420px] mx-auto"
        onSubmit={(e) => {
          e.preventDefault();
          if (!problem) void save();
        }}
      >
        <Avatar avatarId={avatarId} name={name} className="h-28 w-28 mx-auto rounded-[28px] text-[34px]" />

        <div className="space-y-2">
          <label htmlFor="profile-name" className="block text-[13px] text-[#9b9ba8]">Name</label>
          <input
            id="profile-name"
            value={name}
            maxLength={MAX_NAME_LENGTH}
            autoComplete="off"
            enterKeyHint="done"
            onChange={(e) => setName(e.target.value)}
            className={field}
          />
          {name && problem && <p role="alert" className="text-[13px] text-rose-300">{problem}</p>}
          {!profile && (
            <div className="flex flex-wrap gap-2 pt-1">
              {suggestedNames(taken).map((suggestion) => (
                <button key={suggestion} type="button" onClick={() => setName(suggestion)} className="btn-press min-h-[36px] px-3 rounded-full bg-white/[0.07] text-[13px]">
                  {suggestion}
                </button>
              ))}
            </div>
          )}
        </div>

        <fieldset className="space-y-2">
          <legend className="text-[13px] text-[#9b9ba8] mb-2">Avatar</legend>
          <div className="grid grid-cols-4 gap-3">
            {AVATAR_IDS.map((id) => (
              <button
                key={id}
                type="button"
                aria-label={id}
                aria-pressed={avatarId === id}
                onClick={() => setAvatarId(id)}
                className={`btn-press relative aspect-square rounded-2xl ${avatarId === id ? "ring-2 ring-white" : ""}`}
              >
                <Avatar avatarId={id} name={id} className="h-full w-full rounded-2xl" />
                {avatarId === id && (
                  <span className="absolute -top-1 -right-1 h-5 w-5 rounded-full bg-white text-black flex items-center justify-center">
                    <Check className="h-3.5 w-3.5" aria-hidden="true" />
                  </span>
                )}
              </button>
            ))}
          </div>
        </fieldset>

        {urlOpen ? (
          <div className="space-y-2">
            <label htmlFor="profile-image-url" className="block text-[13px] text-[#9b9ba8]">Image link</label>
            <input
              id="profile-image-url"
              type="url"
              inputMode="url"
              autoCapitalize="none"
              autoCorrect="off"
              placeholder="https://"
              value={url}
              onChange={(e) => {
                setUrl(e.target.value);
                setPreview(null);
                setPreviewState("idle");
              }}
              className={field}
            />
            {preview && (
              <div className="flex items-center gap-3 animate-view">
                <img src={preview} alt="Square crop preview" className="h-24 w-24 rounded-2xl object-cover" />
                <button
                  type="button"
                  onClick={() => {
                    setAvatarId(preview);
                    setUrlOpen(false);
                    setPreview(null);
                    setUrl("");
                  }}
                  className={secondary}
                >
                  Use this picture
                </button>
              </div>
            )}
            {previewState === "failed" && (
              <p role="alert" className="text-[13px] text-rose-300">
                Couldn't load that picture. Check the link and retry, or choose a preset.
              </p>
            )}
            <div className="flex gap-2">
              <button type="button" onClick={() => void loadPreview()} disabled={!url.trim().startsWith("https://") || previewState === "loading"} className={secondary}>
                {previewState === "loading" ? "Loading…" : previewState === "failed" ? "Retry" : "Preview"}
              </button>
              <button type="button" onClick={() => setUrlOpen(false)} className={secondary}>
                Choose a preset
              </button>
            </div>
          </div>
        ) : (
          <button type="button" onClick={() => setUrlOpen(true)} className={secondary}>
            Use image URL
          </button>
        )}

        <div className="rounded-2xl bg-[#111115] border border-white/[0.08] divide-y divide-white/[0.06]">
          <label className="flex items-center justify-between gap-3 min-h-[52px] px-3.5">
            <span className="flex items-center gap-2.5 text-[14px]">
              <Lock className="h-4 w-4" aria-hidden="true" /> Lock with a PIN
            </span>
            <input
              type="checkbox"
              className="h-5 w-5 accent-[#e5a93b]"
              checked={locked}
              onChange={(e) => {
                if (e.target.checked && !profile?.locked) return setStep({ kind: "pin", first: null });
                setLocked(e.target.checked);
                if (!e.target.checked) setNewPin(null);
              }}
            />
          </label>
          {locked && profile?.locked && (
            <button type="button" onClick={() => setStep({ kind: "pin", first: null })} className="w-full text-left min-h-[48px] px-3.5 text-[14px]">
              {newPin ? "New PIN set" : "Change PIN"}
            </button>
          )}
          {locked && newPin && (
            <label className="flex items-center justify-between gap-3 min-h-[52px] px-3.5 text-[14px]">
              Create a recovery code
              <input type="checkbox" className="h-5 w-5 accent-[#e5a93b]" checked={withRecovery} onChange={(e) => setWithRecovery(e.target.checked)} />
            </label>
          )}
        </div>

        {error && <p role="alert" className="text-[13px] text-rose-300">{error}</p>}

        <button type="submit" disabled={Boolean(problem) || saving} className={primary}>
          {saving ? "Saving…" : "Save"}
        </button>

        {profile && profiles.length > 1 && (
          deleteName === null ? (
            <button type="button" onClick={() => setDeleteName("")} className="w-full min-h-[44px] text-[14px] text-rose-300">
              Delete profile
            </button>
          ) : (
            <div className="space-y-2 rounded-2xl border border-rose-400/30 p-3.5 animate-view">
              <p className="text-[13.5px] leading-relaxed">
                This removes {profile.name}'s watch history, progress, Watchlist and preferences. Downloads stay.
              </p>
              <label htmlFor="profile-delete" className="block text-[13px] text-[#9b9ba8]">
                Type {profile.name} to confirm
              </label>
              <input id="profile-delete" value={deleteName} autoCapitalize="none" autoCorrect="off" onChange={(e) => setDeleteName(e.target.value)} className={field} />
              <button type="button" disabled={deleteName.trim() !== profile.name || saving} onClick={() => void remove()} className="btn-press w-full min-h-[48px] rounded-xl bg-rose-500 text-white font-semibold disabled:opacity-40">
                Delete {profile.name}
              </button>
              <button type="button" onClick={() => setDeleteName(null)} className={secondary}>
                Keep profile
              </button>
            </div>
          )
        )}
      </form>
    </div>
  );
}
