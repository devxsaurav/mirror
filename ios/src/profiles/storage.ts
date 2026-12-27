/**
 * Keeps WebView-side personal data (recent searches, language and quality choices, imported lists)
 * separate per profile. Shared code reads fixed localStorage keys, so switching moves the values.
 */
export const PERSONAL_KEYS = [
  "mirror.ios.recentSearches",
  "mirror.ios.downloadQuality",
  "mirror.downloadLangsByShow",
  "mirror.anime.prefs.v1",
  "mirror.anime.malImport.v1",
];

const OWNER_KEY = "mirror.profile.owner";
/** Live keys are mid-swap and belong to nobody. */
const SWAPPING = "-";

type Store = Pick<Storage, "getItem" | "setItem" | "removeItem">;

const scoped = (profileId: string, key: string) => `mirror.profile.${profileId}.${key}`;

function copy(store: Store, from: string, to: string) {
  const value = store.getItem(from);
  if (value === null) store.removeItem(to);
  else store.setItem(to, value);
}

/**
 * Makes the live keys hold `profileId`'s values. `legacyOwnerId` claims data written before
 * profiles existed. Safe to run again after an interruption.
 */
export function activatePersonalData(
  profileId: string,
  legacyOwnerId: string,
  store: Store = localStorage,
): void {
  const owner = store.getItem(OWNER_KEY) ?? legacyOwnerId;
  if (owner === profileId) {
    store.setItem(OWNER_KEY, profileId);
    return;
  }
  if (owner !== SWAPPING) {
    for (const key of PERSONAL_KEYS) copy(store, key, scoped(owner, key));
  }
  store.setItem(OWNER_KEY, SWAPPING);
  for (const key of PERSONAL_KEYS) copy(store, scoped(profileId, key), key);
  store.setItem(OWNER_KEY, profileId);
}

export function forgetPersonalData(profileId: string, store: Store = localStorage): void {
  for (const key of PERSONAL_KEYS) store.removeItem(scoped(profileId, key));
  if (store.getItem(OWNER_KEY) === profileId) {
    for (const key of PERSONAL_KEYS) store.removeItem(key);
    store.setItem(OWNER_KEY, SWAPPING);
  }
}
