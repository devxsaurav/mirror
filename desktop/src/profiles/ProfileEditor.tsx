import { useState, type FormEvent } from "react";
import { Avatar, AVATAR_SETS } from "./Avatar";
import { profileApi, profileError, type Profile } from "./commands";
import { Dialog } from "./Dialog";
import { forgetStorage } from "./session";
import { dangerButton, digits, field, primaryButton, quietButton } from "./ui";

const NAME_IDEAS = ["Me", "Family", "Guest", "Movie Night", "Weekend"];

function PinField({
  label,
  value,
  onChange,
}: {
  label: string;
  value: string;
  onChange: (value: string) => void;
}) {
  return (
    <label className="block space-y-1.5 text-[12px] text-[var(--ink-secondary)]">
      <span>{label}</span>
      <input
        type="password"
        inputMode="numeric"
        autoComplete="off"
        value={value}
        onChange={(e) => onChange(digits(e.target.value))}
        className={`${field} tracking-[0.4em]`}
      />
    </label>
  );
}

export function ProfileEditor({
  profile,
  profiles,
  onClose,
  onSaved,
}: {
  /** null creates a new profile. */
  profile: Profile | null;
  profiles: Profile[];
  onClose: () => void;
  onSaved: () => void;
}) {
  const unusedIdeas = NAME_IDEAS.filter(
    (idea) => !profiles.some((p) => p.name.toLowerCase() === idea.toLowerCase()),
  );
  const [name, setName] = useState(profile?.name ?? "");
  const [avatar, setAvatar] = useState(
    () =>
      profile?.avatarId ??
      AVATAR_SETS.flatMap((set) => set.ids).find((id) => !profiles.some((p) => p.avatarId === id)) ??
      "fox",
  );
  const [urlOpen, setUrlOpen] = useState(false);
  const [url, setUrl] = useState("");
  const [loadingImage, setLoadingImage] = useState(false);
  const [imageError, setImageError] = useState<string | null>(null);

  const [currentPin, setCurrentPin] = useState("");
  const [lock, setLock] = useState<"keep" | "set" | "remove">("keep");
  const [pin, setPin] = useState("");
  const [pinAgain, setPinAgain] = useState("");
  const [wantCode, setWantCode] = useState(true);

  const [confirmDelete, setConfirmDelete] = useState(false);
  const [typedName, setTypedName] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [recoveryCode, setRecoveryCode] = useState<string | null>(null);

  const needsPin = profile?.locked ?? false;
  const pinReady = lock !== "set" || (pin.length === 4 && pin === pinAgain);
  const ready = name.trim() !== "" && pinReady && (!needsPin || currentPin.length === 4) && !busy;

  const preview = async () => {
    setLoadingImage(true);
    setImageError(null);
    try {
      setAvatar(await profileApi.previewAvatar(url.trim()));
    } catch (e) {
      setImageError(profileError(e));
    } finally {
      setLoadingImage(false);
    }
  };

  const save = async (event: FormEvent) => {
    event.preventDefault();
    if (!ready) return;
    setBusy(true);
    setError(null);
    try {
      const newPin = lock === "set" ? pin : null;
      let code: string | null = null;
      if (!profile) {
        code = (
          await profileApi.create({
            name: name.trim(),
            avatarId: avatar,
            pin: newPin,
            withRecoveryCode: newPin !== null && wantCode,
          })
        ).recoveryCode;
      } else {
        const current = needsPin ? currentPin : null;
        await profileApi.update(profile.id, current, name.trim(), avatar);
        if (lock !== "keep") {
          code = await profileApi.setPin(profile.id, current, newPin, newPin !== null && wantCode);
        }
      }
      if (code) {
        setRecoveryCode(code);
        setBusy(false);
      } else {
        onSaved();
      }
    } catch (e) {
      setError(profileError(e));
      setBusy(false);
    }
  };

  const remove = async () => {
    if (!profile) return;
    setBusy(true);
    setError(null);
    try {
      await profileApi.remove(profile.id, typedName, needsPin ? currentPin : null);
      forgetStorage(profile.id);
      onSaved();
    } catch (e) {
      setError(profileError(e));
      setBusy(false);
    }
  };

  if (recoveryCode) {
    return (
      <Dialog label="Recovery code" onClose={onSaved}>
        <h2 className="font-display text-[19px] font-semibold">Write down this recovery code</h2>
        <p className="mt-2 text-[13px] leading-relaxed text-[var(--ink-secondary)]">
          It unlocks {name.trim()} once if the PIN is forgotten. It won’t be shown again.
        </p>
        <p className="font-mono-num my-5 select-all rounded-xl bg-[var(--surface-inset)] px-4 py-4 text-center text-[20px]">
          {recoveryCode}
        </p>
        <div className="flex justify-end">
          <button type="button" autoFocus onClick={onSaved} className={primaryButton}>
            I’ve saved it
          </button>
        </div>
      </Dialog>
    );
  }

  return (
    <Dialog label={profile ? `Edit ${profile.name}` : "Add profile"} onClose={onClose}>
      <form onSubmit={save} className="space-y-5">
        <div className="flex items-center gap-4">
          <Avatar id={avatar} name={name} className="h-20 w-20 rounded-2xl" />
          <label className="min-w-0 flex-1 space-y-1.5 text-[12px] text-[var(--ink-secondary)]">
            <span>Name</span>
            <input
              autoFocus
              value={name}
              maxLength={40}
              onChange={(e) => setName(e.target.value)}
              className={field}
            />
          </label>
        </div>

        {!profile && unusedIdeas.length > 0 && (
          <div className="flex flex-wrap gap-1.5" role="group" aria-label="Name suggestions">
            {unusedIdeas.map((idea) => (
              <button
                key={idea}
                type="button"
                onClick={() => setName(idea)}
                className="btn-press h-7 cursor-pointer rounded-full bg-white/[0.06] px-3 text-[12px] text-[var(--ink-secondary)] hover:bg-white/[0.12] hover:text-[var(--ink-primary)]"
              >
                {idea}
              </button>
            ))}
          </div>
        )}

        <fieldset className="space-y-2">
          <legend className="mb-2 text-[13px] font-medium">Picture</legend>
          {AVATAR_SETS.map((set) => (
            <div key={set.label} className="flex items-center gap-3">
              <span className="w-16 text-[12px] text-[var(--ink-muted)]">{set.label}</span>
              <div className="flex gap-2">
                {set.ids.map((id) => (
                  <button
                    key={id}
                    type="button"
                    aria-label={id}
                    aria-pressed={avatar === id}
                    onClick={() => setAvatar(id)}
                    className={`btn-press cursor-pointer rounded-xl p-0.5 ring-2 ${
                      avatar === id ? "ring-[var(--accent)]" : "ring-transparent hover:ring-white/25"
                    }`}
                  >
                    <Avatar id={id} name={id} className="h-11 w-11 rounded-[10px]" />
                  </button>
                ))}
              </div>
            </div>
          ))}
          <button
            type="button"
            aria-expanded={urlOpen}
            onClick={() => setUrlOpen((open) => !open)}
            className="cursor-pointer text-[12px] font-medium text-[var(--ink-secondary)] underline underline-offset-4 hover:text-[var(--ink-primary)]"
          >
            Use image URL
          </button>
          {urlOpen && (
            <div className="space-y-2">
              <div className="flex gap-2">
                <input
                  type="url"
                  aria-label="Image link"
                  placeholder="https://"
                  value={url}
                  onChange={(e) => setUrl(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter") {
                      e.preventDefault();
                      void preview();
                    }
                  }}
                  className={field}
                />
                <button
                  type="button"
                  disabled={!url.trim() || loadingImage}
                  onClick={() => void preview()}
                  className={quietButton}
                >
                  {loadingImage ? "Loading…" : imageError ? "Retry" : "Preview"}
                </button>
              </div>
              <p
                role="status"
                className={`text-[12px] ${imageError ? "text-rose-200" : "text-[var(--ink-muted)]"}`}
              >
                {imageError ??
                  (avatar.startsWith("data:")
                    ? "Cropped to a square. Save to keep it."
                    : "Public HTTPS links to JPEG, PNG or WebP. A small copy is saved on this device.")}
              </p>
            </div>
          )}
        </fieldset>

        <fieldset className="space-y-3 border-t border-[var(--hairline)] pt-4">
          {needsPin && (
            <PinField label="Current PIN" value={currentPin} onChange={setCurrentPin} />
          )}
          <div className="flex flex-wrap gap-x-4 gap-y-1.5 text-[13px]">
            {(
              needsPin
                ? ([
                    ["keep", "Keep PIN"],
                    ["set", "Change PIN"],
                    ["remove", "Remove lock"],
                  ] as const)
                : ([
                    ["keep", "No lock"],
                    ["set", "Lock with a PIN"],
                  ] as const)
            ).map(([value, label]) => (
              <label key={value} className="flex cursor-pointer items-center gap-1.5">
                <input
                  type="radio"
                  name="lock"
                  checked={lock === value}
                  onChange={() => setLock(value)}
                  className="accent-[var(--accent)]"
                />
                {label}
              </label>
            ))}
          </div>
          {lock === "set" && (
            <>
              <div className="grid grid-cols-2 gap-3">
                <PinField label="4-digit PIN" value={pin} onChange={setPin} />
                <PinField label="Repeat PIN" value={pinAgain} onChange={setPinAgain} />
              </div>
              {pinAgain.length === 4 && pin !== pinAgain && (
                <p role="alert" className="text-[12px] text-rose-200">
                  The PINs don’t match.
                </p>
              )}
              <label className="flex cursor-pointer items-center gap-2 text-[12px] text-[var(--ink-secondary)]">
                <input
                  type="checkbox"
                  checked={wantCode}
                  onChange={(e) => setWantCode(e.target.checked)}
                  className="accent-[var(--accent)]"
                />
                Give me a recovery code in case I forget it
              </label>
            </>
          )}
        </fieldset>

        {confirmDelete && profile && (
          <div className="space-y-2.5 rounded-xl border border-rose-400/25 bg-rose-500/[0.07] p-3.5">
            <p className="text-[13px] leading-relaxed">
              This removes {profile.name}’s watchlist, history, resume points and settings.
              Downloads stay on this device.
            </p>
            <label className="block space-y-1.5 text-[12px] text-[var(--ink-secondary)]">
              <span>Type “{profile.name}” to confirm</span>
              <input
                autoFocus
                value={typedName}
                onChange={(e) => setTypedName(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === "Enter") e.preventDefault();
                }}
                className={field}
              />
            </label>
            <button
              type="button"
              disabled={
                busy || typedName.trim() !== profile.name || (needsPin && currentPin.length !== 4)
              }
              onClick={() => void remove()}
              className={dangerButton}
            >
              Delete profile
            </button>
          </div>
        )}

        {error && (
          <p role="alert" className="text-[13px] text-rose-200">
            {error}
          </p>
        )}

        <div className="flex items-center justify-between gap-3">
          {profile && profiles.length > 1 ? (
            <button
              type="button"
              onClick={() => setConfirmDelete((open) => !open)}
              className="cursor-pointer text-[13px] text-rose-300 hover:text-rose-200"
            >
              {confirmDelete ? "Keep profile" : "Delete…"}
            </button>
          ) : (
            <span />
          )}
          <div className="flex gap-2">
            <button type="button" onClick={onClose} className={quietButton}>
              Cancel
            </button>
            <button type="submit" disabled={!ready} className={primaryButton}>
              {busy ? "Saving…" : profile ? "Save" : "Add profile"}
            </button>
          </div>
        </div>
      </form>
    </Dialog>
  );
}
