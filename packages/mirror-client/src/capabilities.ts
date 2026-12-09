export interface PlatformCapabilities {
  platform: "desktop" | "ios" | string;
  cast: boolean;
  mpv: boolean;
  nativePlayer: boolean;
  downloads: boolean;
  downloadMode: "mp4-remux" | "hls-segments" | string;
  autoUpdate: boolean;
  ffmpegInstall: boolean;
  pip: boolean;
  airplay: boolean;
  backgroundAudio: boolean;
}

export const DEFAULT_DESKTOP_CAPABILITIES: PlatformCapabilities = {
  platform: "desktop",
  cast: true,
  mpv: true,
  nativePlayer: false,
  downloads: true,
  downloadMode: "mp4-remux",
  autoUpdate: true,
  ffmpegInstall: true,
  pip: true,
  airplay: false,
  backgroundAudio: false,
};

export const DEFAULT_IOS_CAPABILITIES: PlatformCapabilities = {
  platform: "ios",
  cast: false,
  mpv: false,
  nativePlayer: true,
  downloads: true,
  downloadMode: "hls-segments",
  autoUpdate: false,
  ffmpegInstall: false,
  pip: true,
  airplay: true,
  backgroundAudio: true,
};

export function isCastSupported(caps?: PlatformCapabilities | null): boolean {
  return caps ? caps.cast : true;
}

export function isMpvSupported(caps?: PlatformCapabilities | null): boolean {
  return caps ? caps.mpv : true;
}

export function isNativePlayerSupported(caps?: PlatformCapabilities | null): boolean {
  return Boolean(caps?.nativePlayer);
}

export function isAutoUpdateSupported(caps?: PlatformCapabilities | null): boolean {
  return caps ? caps.autoUpdate : true;
}

export function isFfmpegInstallSupported(caps?: PlatformCapabilities | null): boolean {
  return caps ? caps.ffmpegInstall : true;
}

/**
 * Returns true when offline downloads can be started right now.
 * - On iOS (`downloadMode === "hls-segments"`), segments are saved directly without ffmpeg.
 * - On Desktop (`downloadMode === "mp4-remux"`), ffmpeg must be available.
 */
export function canStartDownloads(
  caps: PlatformCapabilities | null | undefined,
  ffmpegAvailable: boolean,
): boolean {
  const effective = caps ?? DEFAULT_DESKTOP_CAPABILITIES;
  if (!effective.downloads) return false;
  if (effective.downloadMode === "hls-segments") return true;
  return ffmpegAvailable;
}

export interface VisibleFeatureFlags {
  showCast: boolean;
  showMpv: boolean;
  showUpdater: boolean;
  showFfmpegBanner: boolean;
  showNativePlayerControls: boolean;
}

export function getVisibleFeatureFlags(
  caps: PlatformCapabilities | null | undefined,
  ffmpegAvailable = false,
): VisibleFeatureFlags {
  const effective = caps ?? DEFAULT_DESKTOP_CAPABILITIES;
  return {
    showCast: effective.cast,
    showMpv: effective.mpv,
    showUpdater: effective.autoUpdate,
    showFfmpegBanner:
      effective.downloads &&
      effective.downloadMode !== "hls-segments" &&
      !ffmpegAvailable &&
      effective.ffmpegInstall,
    showNativePlayerControls: effective.nativePlayer,
  };
}
