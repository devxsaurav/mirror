export interface MirrorLogoProps {
  size?: number;
  className?: string;
}

/**
 * Official Mirror cinema aperture mark (warm amber #E5A93C + warm alabaster #F3F2EE
 * on obsidian #0E0E12), matching Mirror Android.
 */
export function MirrorLogo({ size = 28, className = "" }: MirrorLogoProps) {
  return (
    <svg
      viewBox="0 0 108 108"
      width={size}
      height={size}
      aria-hidden="true"
      className={`shrink-0 ${className}`}
    >
      <rect x="0" y="0" width="108" height="108" rx="24" fill="#0E0E12" />
      <rect
        x="1.5"
        y="1.5"
        width="105"
        height="105"
        rx="22.5"
        fill="none"
        stroke="#272730"
        strokeWidth="3"
      />
      <path fill="#E5A93C" d="M36,30 L42,30 L42,78 L36,78 Z" />
      <path fill="#F3F2EE" d="M48,32 L76,54 L48,76 Z" />
    </svg>
  );
}
