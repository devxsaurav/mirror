import { useState } from "react";

interface AvatarProps {
  avatarId: string;
  name: string;
  className?: string;
}

/** `avatarId` is a bundled ID or a saved image data URL. Initials cover anything that won't load. */
export function Avatar({ avatarId, name, className = "" }: AvatarProps) {
  const src = avatarId.startsWith("data:image/") ? avatarId : `/avatars/avatar_${avatarId}.png`;
  const [failed, setFailed] = useState<string | null>(null);
  const initials = name
    .trim()
    .split(/\s+/)
    .slice(0, 2)
    .map((word) => [...word][0] ?? "")
    .join("")
    .toLocaleUpperCase();

  return (
    <span
      aria-hidden="true"
      className={`block overflow-hidden bg-[#202028] flex items-center justify-center font-semibold text-[#f4f4f6] ${className}`}
    >
      {failed === src ? (
        initials || "?"
      ) : (
        <img
          src={src}
          alt=""
          draggable={false}
          onError={() => setFailed(src)}
          className="h-full w-full object-cover"
        />
      )}
    </span>
  );
}
