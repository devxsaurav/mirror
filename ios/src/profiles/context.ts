import { createContext, useContext } from "react";
import type { Profile } from "./backend";

export interface ProfilesValue {
  current: Profile;
  profiles: Profile[];
  /** Quick switch sheet. */
  openSwitcher: () => void;
  /** Bumped when the switcher asks the app to show History. */
  historyRequest: number;
  /** Add, edit and delete profiles. */
  openManage: () => void;
}

export const ProfilesContext = createContext<ProfilesValue | null>(null);

export const useProfiles = () => useContext(ProfilesContext);
