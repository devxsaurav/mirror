/** Emitted by the native shell when it locked the viewer while the app was away. */
export const RELOCKED_EVENT = "mirror-profile-relocked";

type VisibilityDocument = Pick<Document, "visibilityState" | "addEventListener" | "removeEventListener">;

interface RelockHandlers {
  /** Only a locked viewer needs covering. */
  locked: boolean;
  setCovered: (covered: boolean) => void;
  /** Commits pending writes while the outgoing session can still accept them. */
  flush: () => Promise<void>;
  /** Resolves true when no viewer is unlocked any more. */
  foregrounded: () => Promise<boolean>;
  relock: () => void;
}

/** Covers the screen while hidden and only uncovers it for a viewer who is still unlocked. */
export function watchVisibility(doc: VisibilityDocument, handlers: RelockHandlers): () => void {
  let request = 0;
  const onVisibility = () => {
    const current = ++request;
    if (doc.visibilityState === "hidden") {
      if (handlers.locked) handlers.setCovered(true);
      void handlers.flush();
      return;
    }
    void handlers
      .foregrounded()
      .catch(() => handlers.locked)
      .then((relocked) => {
        if (current !== request) return;
        if (relocked) handlers.relock();
        else handlers.setCovered(false);
      });
  };
  doc.addEventListener("visibilitychange", onVisibility);
  return () => {
    request++;
    doc.removeEventListener("visibilitychange", onVisibility);
  };
}
