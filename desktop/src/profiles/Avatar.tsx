import { useEffect, useState } from "react";

export const AVATAR_SETS = [
  { label: "Animals", ids: ["fox", "owl", "cat", "bear"] },
  { label: "Space", ids: ["planet", "rocket", "moon", "alien"] },
  { label: "Cinema", ids: ["popcorn", "camera", "ticket", "glasses"] },
];

const avatarSrc = (id: string) =>
  id.startsWith("data:image/jpeg;base64,") ? id : `/avatars/avatar_${id}.png`;

/** Decorative: the profile's name is always written next to it. Falls back to initials. */
export function Avatar({ id, name, className = "" }: { id: string; name: string; className?: string }) {
  const [failed, setFailed] = useState(false);
  useEffect(() => setFailed(false), [id]);
  return (
    <span
      aria-hidden="true"
      className={`relative block shrink-0 overflow-hidden bg-[var(--surface-3)] ${className}`}
    >
      {failed ? (
        <svg viewBox="0 0 40 40" className="h-full w-full fill-[var(--ink-secondary)]">
          <text x="20" y="25" textAnchor="middle" fontSize="15" fontWeight="600">
            {Array.from(name.trim())
              .slice(0, 1)
              .join("")
              .toUpperCase() || "?"}
          </text>
        </svg>
      ) : (
        <img
          src={avatarSrc(id)}
          alt=""
          draggable={false}
          onError={() => setFailed(true)}
          className="h-full w-full object-cover"
        />
      )}
    </span>
  );
}
