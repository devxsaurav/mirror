import { useEffect, useState } from "react";
import { Delete } from "lucide-react";

export const PIN_LENGTH = 4;

interface PinPadProps {
  label: string;
  error?: string | null;
  /** Seconds until another attempt is allowed. */
  retryAfter?: number;
  busy?: boolean;
  onComplete: (pin: string) => void;
}

/** Masked four-digit keypad. Clears itself after each complete entry. */
export function PinPad({ label, error, retryAfter = 0, busy, onComplete }: PinPadProps) {
  const [pin, setPin] = useState("");
  const [wait, setWait] = useState(retryAfter);
  const blocked = busy || wait > 0;

  useEffect(() => setWait(retryAfter), [retryAfter]);
  useEffect(() => {
    if (wait <= 0) return;
    const timer = setTimeout(() => setWait((value) => value - 1), 1000);
    return () => clearTimeout(timer);
  }, [wait]);

  const press = (digit: string) => {
    if (blocked || pin.length >= PIN_LENGTH) return;
    const next = pin + digit;
    setPin(next);
    if (next.length === PIN_LENGTH) {
      setPin("");
      onComplete(next);
    }
  };

  const key =
    "profile-key h-[68px] w-[68px] justify-self-center rounded-full flex items-center justify-center text-[26px] text-[#f4f4f6] cursor-pointer disabled:opacity-40 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60";

  return (
    <div className="flex flex-col items-center gap-5">
      <p className="text-[14px] text-[#d4d4dc] text-center">{label}</p>
      <div className="flex gap-4" role="img" aria-label={`${pin.length} of ${PIN_LENGTH} digits entered`}>
        {Array.from({ length: PIN_LENGTH }, (_, i) => (
          <span
            key={i}
            className={`h-3 w-3 rounded-full border border-white/50 ${i < pin.length ? "bg-white" : ""}`}
          />
        ))}
      </div>
      <p role="alert" className="min-h-[20px] text-[13px] text-rose-300 text-center tabular-nums">
        {wait > 0 ? `Too many tries. Wait ${wait}s.` : busy ? "Checking…" : (error ?? "")}
      </p>
      <div className="grid grid-cols-3 gap-x-6 gap-y-3">
        {["1", "2", "3", "4", "5", "6", "7", "8", "9"].map((digit) => (
          <button key={digit} type="button" disabled={blocked} onClick={() => press(digit)} className={`${key} bg-white/[0.08]`}>
            {digit}
          </button>
        ))}
        <span />
        <button type="button" disabled={blocked} onClick={() => press("0")} className={`${key} bg-white/[0.08]`}>
          0
        </button>
        <button type="button" aria-label="Delete digit" disabled={!pin} onClick={() => setPin(pin.slice(0, -1))} className={key}>
          <Delete className="h-6 w-6" aria-hidden="true" />
        </button>
      </div>
    </div>
  );
}
