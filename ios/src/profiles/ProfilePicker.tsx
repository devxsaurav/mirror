import { useEffect, useRef } from "react";
import { Lock, Pencil, Plus } from "lucide-react";
import type { Profile } from "./backend";
import { Avatar } from "./Avatar";

interface ProfilePickerProps {
  profiles: Profile[];
  lastProfileId: string | null;
  managing: boolean;
  error: string | null;
  onSelect: (profile: Profile) => void;
  onAdd: () => void;
  onToggleManage: () => void;
}

export function ProfilePicker({ profiles, lastProfileId, managing, error, onSelect, onAdd, onToggleManage }: ProfilePickerProps) {
  const lastRef = useRef<HTMLButtonElement>(null);
  // Focus the last viewer without choosing them.
  useEffect(() => lastRef.current?.focus({ preventScroll: true }), []);

  return (
    <div className="profile-screen animate-profile-in">
      <div className="my-auto w-full max-w-[420px] mx-auto py-8 space-y-8">
        <h1 className="font-display text-[26px] font-semibold text-center">
          {managing ? "Manage profiles" : "Who's watching?"}
        </h1>
        <ul className="flex flex-wrap justify-center gap-x-6 gap-y-6">
          {profiles.map((profile, index) => (
            <li key={profile.id} className="profile-tile w-[108px]" style={{ animationDelay: `${Math.min(index, 7) * 35}ms` }}>
              <button
                ref={profile.id === lastProfileId ? lastRef : undefined}
                type="button"
                onClick={() => onSelect(profile)}
                aria-label={`${managing ? "Edit " : ""}${profile.name}${profile.locked ? ", locked" : ""}`}
                className="btn-press w-full flex flex-col items-center gap-2 rounded-3xl focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60"
              >
                <span className="relative">
                  <Avatar avatarId={profile.avatarId} name={profile.name} className="h-[104px] w-[104px] rounded-[28px] text-[32px]" />
                  {(managing || profile.locked) && (
                    <span className="absolute -bottom-1 -right-1 h-7 w-7 rounded-full bg-[#f4f4f6] text-[#08080a] flex items-center justify-center" aria-hidden="true">
                      {managing ? <Pencil className="h-3.5 w-3.5" /> : <Lock className="h-3.5 w-3.5" />}
                    </span>
                  )}
                </span>
                <span className="text-[14px] text-[#d4d4dc] max-w-full truncate">{profile.name}</span>
              </button>
            </li>
          ))}
          {managing && (
            <li className="profile-tile w-[108px]">
              <button type="button" onClick={onAdd} className="btn-press w-full flex flex-col items-center gap-2">
                <span className="h-[104px] w-[104px] rounded-[28px] border border-dashed border-white/25 flex items-center justify-center">
                  <Plus className="h-8 w-8 text-[#9b9ba8]" aria-hidden="true" />
                </span>
                <span className="text-[14px] text-[#d4d4dc]">Add profile</span>
              </button>
            </li>
          )}
        </ul>
        <p role="alert" className="min-h-[20px] text-center text-[13px] text-rose-300">{error}</p>
        <button type="button" onClick={onToggleManage} className="btn-press block mx-auto min-h-[44px] px-5 rounded-xl border border-white/[0.14] text-[14px]">
          {managing ? "Done" : "Manage profiles"}
        </button>
      </div>
    </div>
  );
}
