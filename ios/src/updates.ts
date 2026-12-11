export const ALTSTORE_SOURCE_URL =
  "https://raw.githubusercontent.com/devxsaurav/mirror/releases-meta/altstore-source.json";

export function buildSideStoreInstallUrl(ipaUrl: string): string {
  return `sidestore://install?url=${encodeURIComponent(ipaUrl)}`;
}

export function buildAltStoreInstallUrl(ipaUrl: string): string {
  return `altstore://install?url=${encodeURIComponent(ipaUrl)}`;
}

export function buildSideStoreSourceUrl(): string {
  return `sidestore://source?url=${encodeURIComponent(ALTSTORE_SOURCE_URL)}`;
}

export function buildAltStoreSourceUrl(): string {
  return `altstore://source?url=${encodeURIComponent(ALTSTORE_SOURCE_URL)}`;
}
