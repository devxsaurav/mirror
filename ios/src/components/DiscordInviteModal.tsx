import { api } from "../api";
import { TELEGRAM_URL } from "../community";
import { usePresence } from "../usePresence";
import { useEffect, useRef, useState } from "react";
import {
  Send,
  Copy,
  ExternalLink,
  MessageSquare,
  X,
} from "lucide-react";

interface DiscordInviteModalProps {
  open: boolean;
  inviteUrl: string | null;
  onJoinDiscord: (url: string) => Promise<boolean>;
  onDismiss: () => void;
  onToast: (msg: string) => void;
}

export function DiscordMark({ className = "h-5 w-5" }: { className?: string }) {
  return (
    <svg
      viewBox="0 0 24 24"
      fill="currentColor"
      aria-hidden="true"
      className={className}
    >
      <path d="M20.317 4.37a19.791 19.791 0 0 0-4.885-1.515.074.074 0 0 0-.079.037c-.21.375-.444.864-.608 1.25a18.27 18.27 0 0 0-5.487 0 12.64 12.64 0 0 0-.617-1.25.077.077 0 0 0-.079-.037A19.736 19.736 0 0 0 3.677 4.37a.07.07 0 0 0-.032.027C.533 9.046-.32 13.58.099 18.057a.082.082 0 0 0 .031.057 19.9 19.9 0 0 0 5.993 3.03.078.078 0 0 0 .084-.028c.462-.63.874-1.295 1.226-1.994.021-.041.001-.09-.041-.106a13.107 13.107 0 0 1-1.872-.892.077.077 0 0 1-.008-.128c.126-.094.252-.192.372-.291a.074.074 0 0 1 .077-.01c3.928 1.793 8.18 1.793 12.062 0a.074.074 0 0 1 .078.01c.12.099.246.198.373.292a.077.077 0 0 1-.006.127 12.299 12.299 0 0 1-1.873.892.077.077 0 0 0-.041.107c.36.698.772 1.362 1.225 1.993a.076.076 0 0 0 .084.028 19.839 19.839 0 0 0 6.002-3.03.077.077 0 0 0 .032-.054c.5-5.177-.838-9.674-3.549-13.66a.061.061 0 0 0-.031-.028ZM8.02 15.331c-1.182 0-2.157-1.085-2.157-2.419 0-1.333.956-2.419 2.157-2.419 1.21 0 2.176 1.096 2.157 2.42 0 1.333-.956 2.418-2.157 2.418Zm7.975 0c-1.183 0-2.157-1.085-2.157-2.419 0-1.333.955-2.419 2.157-2.419 1.21 0 2.176 1.096 2.157 2.42 0 1.333-.946 2.418-2.157 2.418Z" />
    </svg>
  );
}

const FOCUS_RING =
  "focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60";

export function DiscordInviteModal({
  open,
  inviteUrl,
  onJoinDiscord,
  onDismiss,
  onToast,
}: DiscordInviteModalProps) {
  const [opening, setOpening] = useState<"discord" | "telegram" | null>(null);
  const [openFailed, setOpenFailed] = useState(false);
  const dialogRef = useRef<HTMLDivElement | null>(null);
  const { shouldRender, exiting } = usePresence(open, 130);

  useEffect(() => {
    if (!open) {
      setOpening(null);
      setOpenFailed(false);
      return;
    }
    const previousFocus = document.activeElement as HTMLElement | null;
    dialogRef.current?.focus();
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.preventDefault();
        onDismiss();
        return;
      }
      if (e.key === "Tab" && dialogRef.current) {
        const focusables = Array.from(
          dialogRef.current.querySelectorAll<HTMLElement>(
            'button:not([disabled]), [href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])',
          ),
        );
        if (focusables.length === 0) return;
        const first = focusables[0];
        const last = focusables[focusables.length - 1];
        const active = document.activeElement as HTMLElement | null;
        if (e.shiftKey) {
          if (!active || !dialogRef.current.contains(active) || active === first || active === dialogRef.current) {
            e.preventDefault();
            last.focus();
          }
        } else if (!active || !dialogRef.current.contains(active) || active === last) {
          e.preventDefault();
          first.focus();
        }
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => {
      window.removeEventListener("keydown", onKeyDown);
      if (previousFocus && document.contains(previousFocus)) {
        previousFocus.focus();
      }
    };
  }, [open, onDismiss]);

  if (!shouldRender) return null;

  const handleJoin = async () => {
    if (!inviteUrl || opening) return;
    setOpening("discord");
    setOpenFailed(false);
    try {
      const ok = await onJoinDiscord(inviteUrl);
      if (ok) {
        onDismiss();
      } else {
        setOpenFailed(true);
      }
    } finally {
      setOpening(null);
    }
  };

  const handleCopy = async () => {
    if (!inviteUrl) return;
    try {
      await navigator.clipboard.writeText(inviteUrl);
      onToast("Discord invite link copied");
    } catch {
      onToast(`Invite link: ${inviteUrl}`);
    }
  };

  return (
    <div
      className={`fixed inset-0 z-50 bg-black/75 backdrop-blur-sm flex items-end sm:items-center justify-center pl-[calc(env(safe-area-inset-left,0px)+16px)] pr-[calc(env(safe-area-inset-right,0px)+16px)] pt-[calc(env(safe-area-inset-top,0px)+16px)] pb-[calc(env(safe-area-inset-bottom,0px)+16px)] overflow-y-auto scroll-touch ${
        exiting ? "animate-backdrop-out pointer-events-none" : "animate-backdrop"
      }`}
      onClick={(e) => {
        if (e.target === e.currentTarget) onDismiss();
      }}
    >
      <div
        ref={dialogRef}
        tabIndex={-1}
        role="dialog"
        aria-modal="true"
        aria-labelledby="ios-discord-invite-title"
        aria-describedby="ios-discord-invite-desc"
        className={`surface-popover max-h-full overflow-y-auto w-full max-w-[404px] rounded-2xl p-5 space-y-4 outline-none ${
          exiting ? "animate-modal-out" : "animate-modal"
        }`}
      >
        <div className="flex items-start justify-between gap-3">
          <div className="flex items-center gap-3 min-w-0">
            <div className="h-11 w-11 rounded-xl bg-[#5865F2]/15 border border-[#7B86FF]/35 text-[#A5AEFF] flex items-center justify-center shrink-0">
              <MessageSquare className="h-5 w-5" />
            </div>
            <div className="min-w-0">
              <h2
                id="ios-discord-invite-title"
                className="font-display text-[19px] font-semibold text-[#f4f4f6] leading-tight"
              >
                Mirror community
              </h2>
            </div>
          </div>

          <button
            type="button"
            onClick={onDismiss}
            aria-label="Dismiss community invitation"
            className={`btn-press min-h-[44px] min-w-[44px] -mr-2 -mt-2 rounded-xl text-[#9b9ba8] active:bg-white/[0.08] flex items-center justify-center shrink-0 cursor-pointer ${FOCUS_RING}`}
          >
            <X className="h-4.5 w-4.5" aria-hidden="true" />
          </button>
        </div>

        <p
          id="ios-discord-invite-desc"
          className="text-[13.5px] leading-[1.5] text-[#9b9ba8]"
        >
          Chat about movies and report bugs on Discord. Join Telegram for release notes and direct downloads.
        </p>

        {inviteUrl === null && (
          <div
            role="status"
            className="rounded-xl bg-[#17171d] border border-white/[0.08] px-3.5 py-2.5 text-[12.5px] text-[#9b9ba8] leading-relaxed"
          >
            The Discord invite link is currently unavailable in this build. Check back after the
            next update.
          </div>
        )}

        {inviteUrl !== null && openFailed && (
          <div
            role="alert"
            className="rounded-xl bg-rose-500/10 border border-rose-400/30 p-3 space-y-2.5"
          >
            <p className="text-[12.5px] text-rose-200 leading-relaxed">
              Couldn’t open Discord or Safari right now. Copy the invite link to open it manually.
            </p>
            <div className="rounded-lg bg-[#0a0a0f] border border-white/[0.08] px-2.5 py-2 font-mono-num text-[11.5px] text-[#d4d4dc] break-all select-all">
              {inviteUrl}
            </div>
            <button
              type="button"
              onClick={() => void handleCopy()}
              className={`btn-press w-full min-h-[44px] px-3.5 rounded-xl bg-white/[0.08] border border-white/[0.1] text-[#f4f4f6] text-[13px] font-medium inline-flex items-center justify-center gap-1.5 cursor-pointer ${FOCUS_RING}`}
            >
              <Copy className="h-4 w-4" aria-hidden="true" />
              <span>Copy Invite Link</span>
            </button>
          </div>
        )}

        <div className="space-y-1.5 pt-0.5">
          <button
            type="button"
            disabled={!inviteUrl || !!opening}
            onClick={() => void handleJoin()}
            className={`btn-press w-full min-h-[48px] px-4 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[14px] font-semibold inline-flex items-center justify-center gap-2 cursor-pointer disabled:opacity-45 disabled:cursor-not-allowed ${FOCUS_RING}`}
          >
            <DiscordMark />
            <span>
              {!inviteUrl
                ? "Invite Link Unavailable"
                : opening === "discord"
                  ? "Opening Discord…"
                  : "Join Discord"}
            </span>
            {inviteUrl && !opening && <ExternalLink className="h-4 w-4" aria-hidden="true" />}
          </button>

          <button
            type="button"
            disabled={!!opening}
            onClick={async () => {
              setOpening("telegram");
              setOpenFailed(false);
              try {
                await api.openExternalUrl(TELEGRAM_URL);
                onDismiss();
              } catch {
                onToast("Open t.me/getmirror in your browser");
              } finally {
                setOpening(null);
              }
            }}
            className={`btn-press w-full min-h-[48px] px-4 rounded-xl bg-[#12354a] text-[#95dbff] text-[14px] font-semibold inline-flex items-center justify-center gap-2 cursor-pointer disabled:opacity-45 ${FOCUS_RING}`}
          >
            <Send className="h-4.5 w-4.5" aria-hidden="true" />
            Join Telegram
          </button>

          <button
            type="button"
            onClick={onDismiss}
            className={`btn-press w-full min-h-[44px] px-4 rounded-xl text-[#9b9ba8] text-[13.5px] font-medium cursor-pointer ${FOCUS_RING}`}
          >
            Not now
          </button>
        </div>
      </div>
    </div>
  );
}
