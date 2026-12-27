import { Check, History, Lock, Settings2, Sparkles } from "lucide-react";
import type { Profile } from "./backend";
import { Avatar } from "./Avatar";
import { usePresence } from "../usePresence";

interface SwitchSheetProps {
  open: boolean;
  profiles: Profile[];
  currentId: string;
  onSelect: (profile: Profile) => void;
  onManage: () => void;
  onHistory: () => void;
  onClose: () => void;
}

export function SwitchSheet({ open, profiles, currentId, onSelect, onManage, onHistory, onClose }: SwitchSheetProps) {
  const presence = usePresence(open, 150);
  if (!presence.shouldRender) return null;
  const row = "btn-press w-full min-h-[56px] px-3 rounded-xl flex items-center gap-3 text-left text-[15px] active:bg-white/[0.06]";

  // An upgraded install starts as a plain "Main" profile.
  const untouched = profiles.length === 1 && profiles[0].name === "Main" && profiles[0].avatarId === "fox";

  return (
    <div className="fixed inset-0 z-50 flex items-end justify-center">
      <button type="button" aria-label="Close" onClick={onClose} className={`absolute inset-0 bg-black/60 ${presence.exiting ? "animate-backdrop-out" : "animate-backdrop"}`} />
      <div
        role="dialog"
        aria-modal="true"
        aria-label="Switch profile"
        className={`relative surface-popover w-full max-w-[480px] rounded-t-3xl px-3 pt-4 pb-[calc(12px+env(safe-area-inset-bottom,0px))] max-h-[75%] overflow-y-auto ${presence.exiting ? "animate-ios-sheet-out" : "animate-profile-sheet"}`}
      >
        {profiles.map((profile) => (
          <button
            key={profile.id}
            type="button"
            aria-current={profile.id === currentId || undefined}
            onClick={() => (profile.id === currentId ? onClose() : onSelect(profile))}
            className={row}
          >
            <Avatar avatarId={profile.avatarId} name={profile.name} className="h-10 w-10 rounded-xl text-[14px]" />
            <span className="flex-1 truncate">{profile.name}</span>
            {profile.locked && <Lock className="h-4 w-4 text-[#9b9ba8]" aria-label="Locked" />}
            {profile.id === currentId && <Check className="h-4 w-4" aria-hidden="true" />}
          </button>
        ))}
        <button type="button" onClick={onHistory} className={`${row} mt-1 border-t border-white/[0.08] rounded-t-none`}>
          <span className="h-10 w-10 flex items-center justify-center">
            <History className="h-5 w-5" aria-hidden="true" />
          </span>
          Watch history
        </button>
        {untouched && (
          <button type="button" onClick={onManage} className={row}>
            <span className="h-10 w-10 flex items-center justify-center">
              <Sparkles className="h-5 w-5" aria-hidden="true" />
            </span>
            Make it yours
          </button>
        )}
        <button type="button" onClick={onManage} className={row}>
          <span className="h-10 w-10 flex items-center justify-center">
            <Settings2 className="h-5 w-5" aria-hidden="true" />
          </span>
          Manage profiles
        </button>
      </div>
    </div>
  );
}
