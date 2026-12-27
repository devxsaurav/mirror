import { createContext, useContext } from "react";
import type { Profile } from "./commands";

export interface Viewer {
  active: Profile | null;
  profiles: Profile[];
  registerFlush: (flush: () => Promise<void>) => () => void;
  switchProfile: () => void;
  editProfile: () => void;
  /** Playback keeps a locked profile from relocking while the window is away. */
  setPlaybackActive: (active: boolean) => void;
}

export const ViewerContext = createContext<Viewer>({
  active: null,
  profiles: [],
  registerFlush: () => () => {},
  switchProfile: () => {},
  editProfile: () => {},
  setPlaybackActive: () => {},
});

export const useViewer = () => useContext(ViewerContext);
