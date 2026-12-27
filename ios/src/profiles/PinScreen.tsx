import { useState } from "react";
import { ArrowLeft } from "lucide-react";
import { profileApi, profileErrorMessage, retryAfter, type Profile } from "./backend";
import { Avatar } from "./Avatar";
import { PinPad } from "./PinPad";

interface PinScreenProps {
  profile: Profile;
  /** Resolves once the PIN is accepted; rejects with the core's error. */
  verify: (pin: string) => Promise<unknown>;
  /** Called after a recovery code replaced the lock. */
  onRecovered: () => void;
  onBack: () => void;
}

export function PinScreen({ profile, verify, onRecovered, onBack }: PinScreenProps) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [wait, setWait] = useState({ seconds: 0, attempt: 0 });
  const [recovering, setRecovering] = useState(false);
  const [code, setCode] = useState("");

  const fail = (err: unknown) => {
    setError(profileErrorMessage(err));
    setWait((prev) => ({ seconds: retryAfter(err), attempt: prev.attempt + 1 }));
  };

  const run = async (work: () => Promise<unknown>) => {
    setBusy(true);
    setError(null);
    try {
      await work();
    } catch (err) {
      fail(err);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="profile-screen animate-profile-in items-center">
      <button type="button" disabled={busy} onClick={onBack} aria-label="Back to profiles" className="btn-press self-start h-11 w-11 -ml-2.5 flex items-center justify-center rounded-xl">
        <ArrowLeft className="h-5 w-5" aria-hidden="true" />
      </button>
      <div className="my-auto flex flex-col items-center gap-5 py-4">
        <Avatar avatarId={profile.avatarId} name={profile.name} className="h-20 w-20 rounded-3xl text-[26px]" />
        <h1 className="font-display text-[20px] font-semibold">{profile.name}</h1>
        {recovering ? (
          <form
            className="w-full min-w-[280px] space-y-3"
            onSubmit={(e) => {
              e.preventDefault();
              void run(async () => {
                // No new PIN: the lock is removed and can be set again from Manage profiles.
                await profileApi.recover(profile.id, code.trim(), null);
                onRecovered();
              });
            }}
          >
            <label htmlFor="recovery-code" className="block text-[14px] text-center text-[#d4d4dc]">
              Recovery code. Using it removes the PIN.
            </label>
            <input id="recovery-code" value={code} autoCapitalize="characters" autoCorrect="off" autoComplete="off" onChange={(e) => setCode(e.target.value)} className="input-shell w-full min-h-[48px] rounded-xl px-3.5 text-[16px] text-center outline-none" />
            <p role="alert" className="min-h-[20px] text-center text-[13px] text-rose-300">{error}</p>
            <button type="submit" disabled={!code.trim() || busy} className="btn-press w-full min-h-[48px] rounded-xl bg-[#f4f4f6] text-[#08080a] font-semibold disabled:opacity-40">
              Unlock
            </button>
          </form>
        ) : (
          <PinPad
            key={wait.attempt}
            label="Enter PIN"
            error={error}
            retryAfter={wait.seconds}
            busy={busy}
            onComplete={(pin) => void run(() => verify(pin))}
          />
        )}
        <button
          type="button"
          onClick={() => {
            setRecovering((v) => !v);
            setError(null);
          }}
          className="min-h-[44px] px-4 text-[13.5px] text-[#9b9ba8]"
        >
          {recovering ? "Enter PIN instead" : "Forgot PIN?"}
        </button>
      </div>
    </div>
  );
}
