(() => {
  "use strict";

  const RELEASES_API_URL =
    "https://api.github.com/repos/devxsaurav/mirror/releases?per_page=30";

  const PLATFORM_NAMES = {
    windows: "Windows",
    macos: "macOS",
    linux: "Linux",
    android: "Android",
    "android-tv": "Android TV",
    ios: "iPhone & iPad",
  };

  const EASE_OUT = "cubic-bezier(0.22, 1, 0.36, 1)";
  const prefersReducedMotion = () =>
    window.matchMedia("(prefers-reduced-motion: reduce)").matches;

  function detectPlatform() {
    const ua = navigator.userAgent || "";
    const rawPlatform = (
      (navigator.userAgentData &&
        typeof navigator.userAgentData.platform === "string" &&
        navigator.userAgentData.platform) ||
      navigator.platform ||
      ""
    ).toLowerCase();

    // Detect Android TV before mobile Android
    if (
      /android/i.test(ua) &&
      /\b(tv|aft[a-z0-9]*|bravia|shield|smarttv|googletv|chromecast|mibox)\b/i.test(
        ua,
      )
    ) {
      return "android-tv";
    }
    if (/android/i.test(ua)) {
      return "android";
    }
    // iPadOS 13+ identifies as Macintosh with touch points
    if (
      /iphone|ipad|ipod/i.test(ua) ||
      (/macintosh/i.test(ua) && navigator.maxTouchPoints > 1)
    ) {
      return "ios";
    }
    if (/windows/i.test(ua)) {
      return "windows";
    }
    if (/macintosh|mac os x/i.test(ua)) {
      return "macos";
    }
    if (/x11|cros|ubuntu|fedora|debian|linux/i.test(ua)) {
      return "linux";
    }
    // Only fall back to platform hints when the UA itself looks like a standard browser
    if (/mozilla\//i.test(ua)) {
      if (rawPlatform.includes("android")) return "android";
      if (rawPlatform.includes("win")) return "windows";
      if (rawPlatform.includes("mac")) {
        return navigator.maxTouchPoints > 1 ? "ios" : "macos";
      }
      if (rawPlatform.includes("linux")) return "linux";
    }
    return null;
  }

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

  function applyDetectedPlatform(platform) {
    const catalog = document.getElementById("platform-catalog");
    const recommendedSlot = document.getElementById("recommended-slot");
    const otherPlatforms = document.getElementById("other-platforms");
    const otherDetails = document.getElementById("other-downloads");
    const otherHint = document.getElementById("other-summary-hint");
    const heroBtn = document.getElementById("hero-download");
    const heroLabel = document.getElementById("hero-download-label");
    const heroSecondary = document.getElementById("hero-secondary");
    const heroMetaDetail = document.getElementById("hero-meta-detail");

    if (!platform || !catalog || !recommendedSlot || !otherPlatforms) {
      return;
    }

    const rows = Array.from(catalog.querySelectorAll("article[data-platform]"));
    const primaryRow = rows.find(
      (row) => row.getAttribute("data-platform") === platform,
    );
    if (!primaryRow) return;

    const primaryLink = primaryRow.querySelector("a[data-asset]");
    if (!primaryLink) return;

    // Build featured recommended card for the detected platform
    const card = document.createElement("div");
    card.className = "recommended-card";
    const note = document.createElement("p");
    note.className = "recommended-note";
    const dot = document.createElement("span");
    dot.className = "recommended-dot";
    dot.setAttribute("aria-hidden", "true");
    note.append(dot, "Recommended for your device");
    card.append(note, primaryRow);
    recommendedSlot.append(card);
    recommendedSlot.hidden = false;

    // Open install steps on the recommended platform
    const primaryHelp = primaryRow.querySelector("details.install-help");
    if (primaryHelp) {
      primaryHelp.open = true;
    }

    // Move all other platforms into "Other downloads" and collapse secondary clutter
    const otherNames = [];
    for (const row of rows) {
      if (row === primaryRow) continue;
      const key = row.getAttribute("data-platform");
      if (key && PLATFORM_NAMES[key]) {
        otherNames.push(PLATFORM_NAMES[key]);
      }
      const cta = row.querySelector("a.row-cta");
      if (cta) {
        cta.classList.remove("button-primary");
        cta.classList.add("button-secondary");
      }
      otherPlatforms.append(row);
    }

    // Hide original empty wrapper cleanly
    catalog.hidden = true;

    // Summarize what is inside "Other downloads"
    const altNames = [];
    if (platform === "windows") altNames.push("MSI");
    if (platform === "linux") altNames.push("DEB", "RPM");
    const hintParts = [...otherNames];
    if (altNames.length > 0) {
      hintParts.unshift(...altNames);
    }
    if (otherHint) {
      otherHint.textContent = hintParts.join(", ");
    }

    // Collapse "Other downloads" by default when a device is matched
    if (otherDetails) {
      otherDetails.open = false;
    }

    // Update hero CTA to point directly to the detected installer
    const dlLabel = primaryLink.getAttribute("data-download-label");
    const dlMeta = primaryLink.getAttribute("data-meta");
    if (heroBtn && heroLabel) {
      heroBtn.href = primaryLink.href;
      heroBtn.setAttribute(
        "data-asset",
        primaryLink.getAttribute("data-asset") || "",
      );
      if (dlLabel) heroLabel.textContent = dlLabel;
    }
    if (heroSecondary) {
      heroSecondary.textContent = "How to install";
    }
    if (heroMetaDetail && dlMeta) {
      heroMetaDetail.textContent = dlMeta;
    }
  }

  async function enhanceReleaseLinks() {
    const versionEls = [
      document.getElementById("version"),
      document.getElementById("downloads-version"),
      document.getElementById("footer-version"),
    ].filter(Boolean);

    const links = document.querySelectorAll("a[data-asset]");
    if (links.length === 0 && versionEls.length === 0) return;

    let releases;
    try {
      const response = await fetch(RELEASES_API_URL, {
        headers: { Accept: "application/vnd.github+json" },
      });
      if (!response.ok) return;
      releases = await response.json();
    } catch {
      return;
    }

    if (!Array.isArray(releases)) return;
    // Newest first. Full releases only, as "latest" would give.
    releases = releases.filter(
      (release) =>
        release &&
        !release.draft &&
        !release.prerelease &&
        typeof release.tag_name === "string" &&
        /^v\d/.test(release.tag_name),
    );
    if (releases.length === 0) return;

    const tag = releases[0].tag_name.trim();
    for (const el of versionEls) {
      el.textContent = tag;
    }

    for (const link of links) {
      const suffix = link.getAttribute("data-asset");
      // A platform can miss a release, so offer its newest build instead of a dead link.
      for (const release of releases) {
        const asset = findAssetBySuffix(release.assets, suffix);
        if (asset) {
          link.href = asset.browser_download_url;
          break;
        }
      }
    }
  }

  function setupStickyHeader() {
    const header = document.getElementById("site-header");
    if (!header) return;
    let ticking = false;
    const sync = () => {
      header.classList.toggle("is-scrolled", window.scrollY > 12);
      ticking = false;
    };
    window.addEventListener(
      "scroll",
      () => {
        if (!ticking) {
          ticking = true;
          window.requestAnimationFrame(sync);
        }
      },
      { passive: true },
    );
    sync();
  }

  function setupRevealObserver() {
    const targets = document.querySelectorAll(".reveal");
    if (targets.length === 0) return;
    if (
      prefersReducedMotion() ||
      typeof IntersectionObserver === "undefined"
    ) {
      for (const el of targets) el.classList.add("is-visible");
      return;
    }
    const observer = new IntersectionObserver(
      (entries) => {
        for (const entry of entries) {
          if (entry.isIntersecting) {
            entry.target.classList.add("is-visible");
            observer.unobserve(entry.target);
          }
        }
      },
      { threshold: 0.08, rootMargin: "0px 0px -32px 0px" },
    );
    for (const el of targets) observer.observe(el);
  }

  function setupAnimatedDisclosures() {
    const detailsList = document.querySelectorAll("details");
    for (const details of detailsList) {
      const summary = details.querySelector(":scope > summary");
      const panel = details.querySelector(":scope > .disclosure-panel");
      if (!summary || !panel) continue;

      let activeAnimation = null;

      summary.addEventListener("click", (event) => {
        if (prefersReducedMotion() || typeof panel.animate !== "function") {
          return;
        }
        event.preventDefault();

        if (activeAnimation) {
          activeAnimation.cancel();
          activeAnimation = null;
        }

        const isClosing = details.open;
        const currentHeight = panel.getBoundingClientRect().height;
        if (isClosing) {
          const anim = panel.animate(
            [
              {
                height: `${currentHeight || panel.scrollHeight}px`,
                opacity: 1,
                transform: "translate3d(0, 0, 0)",
              },
              { height: "0px", opacity: 0, transform: "translate3d(0, -4px, 0)" },
            ],
            { duration: 180, easing: EASE_OUT },
          );
          activeAnimation = anim;
          anim.onfinish = () => {
            details.open = false;
            panel.style.height = "";
            panel.style.opacity = "";
            panel.style.transform = "";
            activeAnimation = null;
          };
          anim.oncancel = () => {
            activeAnimation = null;
          };
        } else {
          details.open = true;
          const endHeight = panel.scrollHeight;
          const anim = panel.animate(
            [
              {
                height: `${currentHeight}px`,
                opacity: currentHeight > 0 ? 0.5 : 0,
                transform: "translate3d(0, -4px, 0)",
              },
              { height: `${endHeight}px`, opacity: 1, transform: "translate3d(0, 0, 0)" },
            ],
            { duration: 240, easing: EASE_OUT },
          );
          activeAnimation = anim;
          anim.onfinish = () => {
            panel.style.height = "";
            panel.style.opacity = "";
            panel.style.transform = "";
            activeAnimation = null;
          };
          anim.oncancel = () => {
            activeAnimation = null;
          };
        }
      });
    }
  }

  function setupCopyButtons() {
    const liveStatus = document.getElementById("live-status");
    const buttons = document.querySelectorAll("button[data-copy]");
    for (const btn of buttons) {
      let timerId = null;
      btn.addEventListener("click", async () => {
        const value = btn.getAttribute("data-copy") || "";
        if (!value) return;
        let ok = false;
        try {
          await navigator.clipboard.writeText(value);
          ok = true;
        } catch {
          const area = document.createElement("textarea");
          area.value = value;
          area.setAttribute("readonly", "");
          area.style.position = "fixed";
          area.style.opacity = "0";
          document.body.append(area);
          area.select();
          try {
            ok = document.execCommand("copy");
          } catch {
            ok = false;
          }
          area.remove();
        }
        if (timerId) window.clearTimeout(timerId);
        btn.textContent = ok ? "Copied" : "Failed";
        btn.classList.toggle("is-copied", ok);
        if (liveStatus) {
          liveStatus.textContent = ok
            ? "Copied to clipboard."
            : "Could not copy automatically.";
        }
        timerId = window.setTimeout(() => {
          btn.textContent = "Copy";
          btn.classList.remove("is-copied");
        }, 1800);
      });
    }
  }

  function init() {
    const detected = detectPlatform();
    applyDetectedPlatform(detected);
    setupStickyHeader();
    setupRevealObserver();
    setupAnimatedDisclosures();
    setupCopyButtons();
    void enhanceReleaseLinks();
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", init, { once: true });
  } else {
    init();
  }
})();
