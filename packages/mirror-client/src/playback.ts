/**
 * Platform-neutral HTML5 video / WKWebView / Safari playback helpers:
 * - MSE / ManagedMediaSource codec probing
 * - Autoplay with muted fallback (for WKWebView where Chromium CLI flags do not apply)
 * - Standard + WebKit-prefixed Fullscreen & Picture-in-Picture helpers
 */

export interface MediaSourceConstructorLike {
  isTypeSupported(type: string): boolean;
}

export interface MediaSourceEnvLike {
  MediaSource?: MediaSourceConstructorLike;
  ManagedMediaSource?: MediaSourceConstructorLike;
}

export const DEFAULT_H264_AAC_MIME = 'video/mp4; codecs="avc1.640028,mp4a.40.2"';

/**
 * Returns true when either standard `MediaSource` or WebKit's `ManagedMediaSource`
 * supports H.264 + AAC fragmented MP4 playback.
 */
export function hasMseH264Support(
  env: MediaSourceEnvLike = globalThis as unknown as MediaSourceEnvLike,
  mime: string = DEFAULT_H264_AAC_MIME,
): boolean {
  const mse = env.MediaSource ?? env.ManagedMediaSource;
  if (!mse || typeof mse.isTypeSupported !== "function") {
    return false;
  }
  try {
    return mse.isTypeSupported(mime);
  } catch {
    return false;
  }
}

export type AutoplayOutcome = "playing" | "muted-fallback" | "blocked" | "error";

export interface AutoplayVideoLike {
  muted: boolean;
  play(): Promise<void> | undefined;
}

/** Returns true when a `video.play()` rejection is caused by browser/WKWebView autoplay policy. */
export function isAutoplayBlockedError(err: unknown): boolean {
  if (!err || typeof err !== "object") return false;
  const name = (err as { name?: unknown }).name;
  return name === "NotAllowedError";
}

/**
 * Attempts to start playback on `<video>`, falling back to muted autoplay when WKWebView / Safari
 * blocks unmuted programmatic playback after an async resolve gap.
 */
export async function attemptVideoAutoplay(
  video: AutoplayVideoLike,
): Promise<AutoplayOutcome> {
  const wasMuted = video.muted;
  try {
    const res = video.play();
    if (res && typeof res.then === "function") {
      await res;
    }
    return "playing";
  } catch (err) {
    if (!isAutoplayBlockedError(err)) {
      return "error";
    }
  }

  if (wasMuted) {
    return "blocked";
  }

  // Fallback: retry muted so playback starts seamlessly and UI can prompt "Unmute".
  video.muted = true;
  try {
    const res = video.play();
    if (res && typeof res.then === "function") {
      await res;
    }
    return "muted-fallback";
  } catch (err) {
    video.muted = false;
    return isAutoplayBlockedError(err) ? "blocked" : "error";
  }
}

export type WebKitPresentationMode = "inline" | "fullscreen" | "picture-in-picture";

export interface WebKitFullscreenElementLike {
  requestFullscreen?: () => Promise<void> | void;
  webkitRequestFullscreen?: () => Promise<void> | void;
}

export interface WebKitDocumentLike {
  fullscreenElement?: Element | null;
  webkitFullscreenElement?: Element | null;
  exitFullscreen?: () => Promise<void> | void;
  webkitExitFullscreen?: () => Promise<void> | void;
  pictureInPictureEnabled?: boolean;
  pictureInPictureElement?: Element | null;
  exitPictureInPicture?: () => Promise<void>;
}

export interface WebKitVideoLike {
  requestPictureInPicture?: () => Promise<unknown>;
  webkitSupportsPresentationMode?: (mode: WebKitPresentationMode) => boolean;
  webkitSetPresentationMode?: (mode: WebKitPresentationMode) => void;
  webkitPresentationMode?: WebKitPresentationMode;
  webkitEnterFullscreen?: () => void;
  webkitExitFullscreen?: () => void;
}

export function getFullscreenElement(
  doc: WebKitDocumentLike | null | undefined,
): Element | null {
  if (!doc) return null;
  return doc.fullscreenElement ?? doc.webkitFullscreenElement ?? null;
}

export async function requestElementFullscreen(
  el: WebKitFullscreenElementLike | null | undefined,
  video?: WebKitVideoLike | null,
): Promise<boolean> {
  if (el?.requestFullscreen) {
    await el.requestFullscreen();
    return true;
  }
  if (el?.webkitRequestFullscreen) {
    await el.webkitRequestFullscreen();
    return true;
  }
  if (video?.webkitEnterFullscreen) {
    video.webkitEnterFullscreen();
    return true;
  }
  return false;
}

export async function exitElementFullscreen(
  doc: WebKitDocumentLike | null | undefined,
  video?: WebKitVideoLike | null,
): Promise<boolean> {
  if (doc?.exitFullscreen && doc.fullscreenElement) {
    await doc.exitFullscreen();
    return true;
  }
  if (doc?.webkitExitFullscreen && doc.webkitFullscreenElement) {
    await doc.webkitExitFullscreen();
    return true;
  }
  if (video?.webkitExitFullscreen) {
    video.webkitExitFullscreen();
    return true;
  }
  return false;
}

export function supportsVideoPip(
  video: WebKitVideoLike | null | undefined,
  doc?: WebKitDocumentLike | null,
): boolean {
  if (!video) return false;
  if (doc?.pictureInPictureEnabled && typeof video.requestPictureInPicture === "function") {
    return true;
  }
  if (
    typeof video.webkitSupportsPresentationMode === "function" &&
    typeof video.webkitSetPresentationMode === "function"
  ) {
    try {
      return video.webkitSupportsPresentationMode("picture-in-picture");
    } catch {
      return false;
    }
  }
  return false;
}

export function isVideoInPip(
  video: WebKitVideoLike | null | undefined,
  doc?: WebKitDocumentLike | null,
): boolean {
  if (!video) return false;
  if (doc?.pictureInPictureElement && doc.pictureInPictureElement === (video as unknown)) {
    return true;
  }
  return video.webkitPresentationMode === "picture-in-picture";
}

export async function toggleVideoPip(
  video: WebKitVideoLike | null | undefined,
  doc?: WebKitDocumentLike | null,
): Promise<{ supported: boolean; active: boolean }> {
  if (!video) return { supported: false, active: false };

  // Prefer standard Picture-in-Picture API when available.
  if (doc?.pictureInPictureEnabled && typeof video.requestPictureInPicture === "function") {
    if (doc.pictureInPictureElement === (video as unknown)) {
      await doc.exitPictureInPicture?.();
      return { supported: true, active: false };
    }
    await video.requestPictureInPicture();
    return { supported: true, active: true };
  }

  // Fallback for Safari / WKWebView on macOS (webkitSetPresentationMode).
  if (
    typeof video.webkitSupportsPresentationMode === "function" &&
    typeof video.webkitSetPresentationMode === "function" &&
    video.webkitSupportsPresentationMode("picture-in-picture")
  ) {
    const nextActive = video.webkitPresentationMode !== "picture-in-picture";
    video.webkitSetPresentationMode(nextActive ? "picture-in-picture" : "inline");
    return { supported: true, active: nextActive };
  }

  return { supported: false, active: false };
}

export async function exitVideoPip(
  video: WebKitVideoLike | null | undefined,
  doc?: WebKitDocumentLike | null,
): Promise<void> {
  if (!video) return;
  if (doc?.pictureInPictureElement === (video as unknown) && doc?.exitPictureInPicture) {
    await doc.exitPictureInPicture().catch(() => {});
    return;
  }
  if (
    video.webkitPresentationMode === "picture-in-picture" &&
    typeof video.webkitSetPresentationMode === "function"
  ) {
    try {
      video.webkitSetPresentationMode("inline");
    } catch {
      // ignore
    }
  }
}
