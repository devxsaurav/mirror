import { useEffect, useState } from "react";

/** Keep closing overlays painted briefly. Focus and event handlers follow open immediately. */
export function useExitPresence(open: boolean, exitMs = 130) {
  const [mounted, setMounted] = useState(open);
  useEffect(() => {
    if (open) {
      setMounted(true);
      return;
    }
    if (!mounted) return;
    if (window.matchMedia?.("(prefers-reduced-motion: reduce)").matches) {
      setMounted(false);
      return;
    }
    const timer = window.setTimeout(() => setMounted(false), exitMs);
    return () => window.clearTimeout(timer);
  }, [open, mounted, exitMs]);
  return open || mounted;
}
