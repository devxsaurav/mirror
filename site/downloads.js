(() => {
  "use strict";

  const RELEASE_API_URL =
    "https://api.github.com/repos/devxsaurav/mirror/releases/latest";

  function findAssetBySuffix(assets, suffix) {
    if (!Array.isArray(assets) || !suffix) return null;
    return (
      assets.find(
        (asset) =>
          asset &&
          typeof asset.name === "string" &&
          typeof asset.browser_download_url === "string" &&
          asset.browser_download_url.startsWith("https://") &&
          asset.name.endsWith(suffix),
      ) || null
    );
  }

  async function enhanceDownloads() {
    const links = document.querySelectorAll("a[data-asset]");
    const versionEl = document.querySelector("span#version");
    if (links.length === 0 && !versionEl) return;

    let release;
    try {
      const response = await fetch(RELEASE_API_URL, {
        headers: { Accept: "application/vnd.github+json" },
      });
      if (!response.ok) return;
      release = await response.json();
    } catch {
      return;
    }

    if (!release || typeof release !== "object") return;

    if (
      versionEl &&
      typeof release.tag_name === "string" &&
      release.tag_name.trim()
    ) {
      versionEl.textContent = release.tag_name.trim();
    }

    for (const link of links) {
      const suffix = link.getAttribute("data-asset");
      const asset = findAssetBySuffix(release.assets, suffix);
      if (asset) {
        link.href = asset.browser_download_url;
      }
    }
  }

  if (document.readyState === "loading") {
    document.addEventListener(
      "DOMContentLoaded",
      () => {
        void enhanceDownloads();
      },
      { once: true },
    );
  } else {
    void enhanceDownloads();
  }
})();
