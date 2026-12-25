import type { SubtitleStyle } from "./types";

/** Player height the old pixel setting is read against when no percentage is saved yet. */
const REFERENCE_HEIGHT = 720;

/** How far up the picture subtitles sit: 0 is the bottom edge, 100 the top. */
export function subtitleHeightPercent(style: SubtitleStyle): number {
  const saved = style.heightPercent;
  if (typeof saved === "number" && Number.isFinite(saved)) {
    return Math.min(100, Math.max(0, saved));
  }
  return Math.round((Math.max(28, style.bottomOffset || 76) / REFERENCE_HEIGHT) * 100);
}

/** CSS `text-shadow` for the chosen shadow and outline. The outline is a ring of hard shadows,
 * which every webview draws the same way, unlike `-webkit-text-stroke`. */
export function subtitleTextShadow(style: SubtitleStyle): string {
  const layers: string[] = [];
  if (style.outline) {
    for (let i = 0; i < 12; i++) {
      const angle = (i * Math.PI) / 6;
      const x = (Math.cos(angle) * 0.07).toFixed(3);
      const y = (Math.sin(angle) * 0.07).toFixed(3);
      layers.push(`${x}em ${y}em 0 #000`);
    }
  }
  if (style.shadow !== false) {
    layers.push("0 2px 6px rgba(0, 0, 0, 0.94)", "0 0 2px rgba(0, 0, 0, 0.98)");
  }
  return layers.length ? layers.join(", ") : "none";
}
