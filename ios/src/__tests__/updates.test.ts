import { describe, expect, it, vi } from "vitest";
import {
  ALTSTORE_SOURCE_URL,
  buildAltStoreInstallUrl,
  buildAltStoreSourceUrl,
  buildSideStoreInstallUrl,
  buildSideStoreSourceUrl,
  copyToClipboard,
} from "../updates";

describe("iOS sideload update URL helpers", () => {
  const sampleIpa =
    "https://github.com/devxsaurav/mirror/releases/download/ios-v0.2.0/Mirror-v0.2.0-ios-unsigned.ipa";

  it("builds valid SideStore and AltStore IPA install handoff URLs", () => {
    const sideStore = buildSideStoreInstallUrl(sampleIpa);
    expect(sideStore.startsWith("sidestore://install?url=")).toBe(true);
    expect(decodeURIComponent(sideStore.slice("sidestore://install?url=".length))).toBe(sampleIpa);

    const altStore = buildAltStoreInstallUrl(sampleIpa);
    expect(altStore.startsWith("altstore://install?url=")).toBe(true);
    expect(decodeURIComponent(altStore.slice("altstore://install?url=".length))).toBe(sampleIpa);
  });

  it("builds valid SideStore and AltStore source subscription URLs", () => {
    expect(ALTSTORE_SOURCE_URL).toBe(
      "https://raw.githubusercontent.com/devxsaurav/mirror/releases-meta/altstore-source.json",
    );

    const sideStoreSource = buildSideStoreSourceUrl();
    expect(sideStoreSource.startsWith("sidestore://source?url=")).toBe(true);
    expect(decodeURIComponent(sideStoreSource.slice("sidestore://source?url=".length))).toBe(
      ALTSTORE_SOURCE_URL,
    );

    const altStoreSource = buildAltStoreSourceUrl();
    expect(altStoreSource.startsWith("altstore://source?url=")).toBe(true);
    expect(decodeURIComponent(altStoreSource.slice("altstore://source?url=".length))).toBe(
      ALTSTORE_SOURCE_URL,
    );
  });

  it("copies trimmed URLs via navigator.clipboard when available", async () => {
    const writeText = vi.fn(async (_text: string) => undefined);
    Object.defineProperty(globalThis, "navigator", {
      value: { clipboard: { writeText } },
      configurable: true,
    });

    expect(await copyToClipboard(`  ${ALTSTORE_SOURCE_URL}  `)).toBe(true);
    expect(writeText).toHaveBeenCalledWith(ALTSTORE_SOURCE_URL);
    expect(await copyToClipboard("   ")).toBe(false);
  });
});
