import { useExitPresence } from "@mirror/ui";

export function usePresence(open: boolean, exitDurationMs = 140) {
  const shouldRender = useExitPresence(open, exitDurationMs);
  return { shouldRender, exiting: !open && shouldRender };
}
