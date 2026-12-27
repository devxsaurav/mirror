import { useEffect, useRef, useState, type KeyboardEvent } from "react";
import { Lock, Pencil, Plus } from "lucide-react";
import { Avatar } from "./Avatar";
import type { Profile } from "./commands";
import { quietButton } from "./ui";

const tile =
  "group flex w-32 cursor-pointer flex-col items-center gap-3 rounded-2xl py-2 outline-none transition-[opacity,transform] duration-250 ease-[var(--ease-out)]";
const face =
  "relative block h-28 w-28 rounded-[32px] ring-2 ring-transparent ring-offset-4 ring-offset-[var(--canvas)] transition-[transform,box-shadow] duration-200 ease-[var(--ease-out)] group-hover:scale-105 group-hover:ring-white/40 group-focus-visible:scale-105 group-focus-visible:ring-[var(--accent)]";

export function ProfilePicker({
  profiles,
  focusId,
  disabled,
  error,
  onSelect,
  onEdit,
  onAdd,
}: {
  profiles: Profile[];
  focusId: string | null;
  disabled: boolean;
  error: string | null;
  onSelect: (profile: Profile) => void;
  onEdit: (profile: Profile) => void;
  onAdd: () => void;
}) {
  const [managing, setManaging] = useState(false);
  const [chosen, setChosen] = useState<string | null>(null);
  const grid = useRef<HTMLDivElement>(null);
  const timer = useRef<number | undefined>(undefined);
  useEffect(() => () => window.clearTimeout(timer.current), []);
  // A failed unlock brings the other profiles back.
  useEffect(() => {
    if (error) setChosen(null);
  }, [error]);

  // Focus the last viewer without selecting them.
  useEffect(() => {
    const buttons = grid.current?.querySelectorAll<HTMLButtonElement>("button");
    const index = Math.max(0, profiles.findIndex((p) => p.id === focusId));
    buttons?.[index]?.focus();
  }, [focusId, profiles.length]);

  const select = (profile: Profile) => {
    if (disabled || chosen) return;
    if (managing) return onEdit(profile);
    setChosen(profile.id);
    // Let the chosen face lift before the library appears.
    timer.current = window.setTimeout(() => onSelect(profile), 220);
  };

  const arrows = (event: KeyboardEvent) => {
    const step = { ArrowLeft: -1, ArrowUp: -1, ArrowRight: 1, ArrowDown: 1 }[event.key];
    if (!step) return;
    event.preventDefault();
    const buttons = Array.from(grid.current?.querySelectorAll<HTMLButtonElement>("button") ?? []);
    const index = buttons.indexOf(document.activeElement as HTMLButtonElement);
    buttons[(index + step + buttons.length) % buttons.length]?.focus();
  };

  return (
    <div className="profile-enter flex w-full max-w-3xl flex-col items-center gap-10">
      <h1 className="font-display text-center text-[34px] font-semibold">
        {managing ? "Manage profiles" : "Who’s watching?"}
      </h1>
      <div ref={grid} onKeyDown={arrows} className="flex flex-wrap justify-center gap-6">
        {profiles.map((profile) => (
          <button
            key={profile.id}
            type="button"
            onClick={() => select(profile)}
            aria-label={`${managing ? "Edit " : ""}${profile.name}${profile.locked ? ", locked" : ""}`}
            className={`${tile} ${
              chosen === null ? "" : chosen === profile.id ? "scale-110" : "opacity-0"
            }`}
          >
            <span className={face}>
              <Avatar
                id={profile.avatarId}
                name={profile.name}
                className="h-full w-full rounded-[32px]"
              />
              {managing ? (
                <span className="absolute inset-0 flex items-center justify-center rounded-[32px] bg-black/55">
                  <Pencil className="h-6 w-6 text-white" />
                </span>
              ) : (
                profile.locked && (
                  <span className="absolute -bottom-1 -right-1 flex h-8 w-8 items-center justify-center rounded-full border border-[var(--hairline-strong)] bg-[var(--surface-2)]">
                    <Lock className="h-3.5 w-3.5 text-[var(--ink-primary)]" />
                  </span>
                )
              )}
            </span>
            <span className="w-full truncate text-[15px] text-[var(--ink-secondary)] group-hover:text-[var(--ink-primary)] group-focus-visible:text-[var(--ink-primary)]">
              {profile.name}
            </span>
          </button>
        ))}
        <button type="button" onClick={onAdd} className={`${tile} ${chosen ? "opacity-0" : ""}`}>
          <span
            className={`${face} flex items-center justify-center border border-dashed border-[var(--hairline-strong)]`}
          >
            <Plus className="h-8 w-8 text-[var(--ink-muted)] group-hover:text-[var(--ink-primary)]" />
          </span>
          <span className="text-[15px] text-[var(--ink-secondary)]">Add profile</span>
        </button>
      </div>
      <p role="alert" className="min-h-5 text-[13px] text-rose-200">
        {error}
      </p>
      <button type="button" onClick={() => setManaging((v) => !v)} className={quietButton}>
        {managing ? "Done" : "Manage profiles"}
      </button>
    </div>
  );
}
