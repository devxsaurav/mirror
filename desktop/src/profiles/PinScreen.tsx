import { useEffect, useRef, useState, type FormEvent } from "react";
import { Avatar } from "./Avatar";
import { profileApi, profileError, retryDelay, type Profile } from "./commands";
import { digits, field, primaryButton, quietButton } from "./ui";

export function PinScreen({
  profile,
  onUnlocked,
  onBack,
}: {
  profile: Profile;
  onUnlocked: () => Promise<void>;
  onBack: () => void;
}) {
  const [pin, setPin] = useState("");
  const [recovering, setRecovering] = useState(false);
  const [code, setCode] = useState("");
  const [newPin, setNewPin] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [wait, setWait] = useState(0);
  const [busy, setBusy] = useState(false);
  const input = useRef<HTMLInputElement>(null);
  const blocked = busy || wait > 0;

  useEffect(() => {
    if (wait <= 0) return;
    const timer = window.setTimeout(() => setWait((s) => s - 1), 1000);
    return () => window.clearTimeout(timer);
  }, [wait]);

  useEffect(() => {
    if (!blocked) input.current?.focus();
  }, [blocked, recovering]);

  const attempt = async (work: () => Promise<void>) => {
    setBusy(true);
    setError(null);
    try {
      await work();
      await onUnlocked();
    } catch (e) {
      setPin("");
      setWait(retryDelay(e));
      setError(profileError(e).replace(/[;,]? ?try again in \d+s/i, ""));
      setBusy(false);
    }
  };

  const enter = (value: string) => {
    setPin(value);
    if (value.length === 4) void attempt(() => profileApi.unlock(profile.id, value));
  };

  const recover = (event: FormEvent) => {
    event.preventDefault();
    if (blocked || !code.trim() || (newPin && newPin.length !== 4)) return;
    void attempt(() => profileApi.recover(profile.id, code.trim(), newPin || null));
  };

  return (
    <div
      className="profile-enter flex w-full max-w-[320px] flex-col items-center gap-4 text-center"
      onKeyDown={(e) => {
        if (!busy && e.key === "Escape") onBack();
      }}
    >
      <Avatar id={profile.avatarId} name={profile.name} className="h-24 w-24 rounded-[28px]" />
      <h1 className="font-display text-[22px] font-semibold">{profile.name}</h1>

      {recovering ? (
        <form onSubmit={recover} className="w-full space-y-3 text-left">
          <label className="block space-y-1.5 text-[12px] text-[var(--ink-secondary)]">
            <span>Recovery code</span>
            <input
              ref={input}
              value={code}
              autoComplete="off"
              spellCheck={false}
              onChange={(e) => setCode(e.target.value)}
              className={`${field} font-mono-num`}
            />
          </label>
          <label className="block space-y-1.5 text-[12px] text-[var(--ink-secondary)]">
            <span>New PIN (leave empty to remove the lock)</span>
            <input
              type="password"
              inputMode="numeric"
              value={newPin}
              onChange={(e) => setNewPin(digits(e.target.value))}
              className={`${field} tracking-[0.4em]`}
            />
          </label>
          <button type="submit" disabled={blocked} className={`${primaryButton} w-full`}>
            Unlock with code
          </button>
        </form>
      ) : (
        <label className="relative block cursor-text rounded-xl p-2 focus-within:ring-1 focus-within:ring-white/30">
          <span className="sr-only">4-digit PIN for {profile.name}</span>
          <input
            ref={input}
            type="password"
            inputMode="numeric"
            autoComplete="off"
            value={pin}
            disabled={blocked}
            onChange={(e) => enter(digits(e.target.value))}
            className="absolute inset-0 opacity-0"
          />
          <span aria-hidden="true" className="flex gap-4 px-2 py-2">
            {[0, 1, 2, 3].map((i) => (
              <span
                key={i}
                className={`h-3.5 w-3.5 rounded-full border transition-[background-color,transform] duration-150 ${
                  i < pin.length
                    ? "scale-110 border-[var(--accent)] bg-[var(--accent)]"
                    : "border-[var(--hairline-strong)] bg-white/[0.06]"
                }`}
              />
            ))}
          </span>
        </label>
      )}

      <p role="alert" className="min-h-9 text-[13px] text-rose-200">
        {wait > 0 ? `Too many attempts. Try again in ${wait}s.` : error}
      </p>

      <div className="flex gap-2">
        <button type="button" disabled={busy} onClick={onBack} className={quietButton}>
          Back
        </button>
        <button
          type="button"
          onClick={() => {
            setRecovering((v) => !v);
            setError(null);
            setPin("");
          }}
          className={quietButton}
        >
          {recovering ? "Enter PIN" : "Forgot PIN?"}
        </button>
      </div>
    </div>
  );
}
