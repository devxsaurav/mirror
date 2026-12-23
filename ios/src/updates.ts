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

export async function copyToClipboard(value: string): Promise<boolean> {
  const trimmed = value.trim();
  if (!trimmed) return false;
  try {
    if (typeof navigator !== "undefined" && navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(trimmed);
      return true;
    }
  } catch {
    // Fall through to execCommand fallback for iOS WKWebView contexts.
  }
  if (typeof document === "undefined") return false;
  try {
    const area = document.createElement("textarea");
    area.value = trimmed;
    area.setAttribute("readonly", "");
    area.style.position = "fixed";
    area.style.opacity = "0";
    document.body.appendChild(area);
    area.select();
    const ok = document.execCommand("copy");
    document.body.removeChild(area);
    return ok;
  } catch {
    return false;
  }
}
