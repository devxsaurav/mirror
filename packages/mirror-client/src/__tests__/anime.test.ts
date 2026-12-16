import { describe, expect, it, vi } from "vitest";
import {
  ANIME_EPISODES_PER_PAGE,
  formatAnimePlaybackError,
  getAnimeEpisodePage,
  getReleasedEpisodeCount,
  patchAnimePreferencesInSettings,
  remapAnimeEpisodesAudio,
  resolveAnimePreferences,
  validateAnimeEpisodeJump,
} from "../anime.ts";
import { createMirrorApi, MIRROR_EVENTS, type MirrorTransport } from "../bridge.ts";
import { DEFAULT_API_CONFIG, type AppSettings, type Episode } from "../types.ts";

const BASE_SETTINGS: AppSettings = {
  playerEngine: "embedded",
  hwAccel: true,
  autoNext: true,
  skipIntro: true,
  defaultAudioLang: "en",
  defaultSubLang: "en",
  subtitleStyle: { fontSize: 24, color: "#ffffff", bgOpacity: 0.72, bottomOffset: 76 },
  tmdbApiKey: "",
  downloadDir: "",
  smartRecommendations: false,
  personalizeRecommendations: true,
  autoUpdate: true,
  apiConfig: { ...DEFAULT_API_CONFIG },
  animeAudioPref: "sub",
  animeProvider: "auto",
  animeSkipIntro: "manual",
  animeSkipOutro: "auto",
};

describe("anime UX helpers", () => {
  it("computes exact 50-episode page boundaries including One Piece 1011 -> page 21", () => {
    expect(ANIME_EPISODES_PER_PAGE).toBe(50);
    expect(getAnimeEpisodePage(1)).toBe(1);
    expect(getAnimeEpisodePage(50)).toBe(1);
    expect(getAnimeEpisodePage(51)).toBe(2);
    expect(getAnimeEpisodePage(1000)).toBe(20);
    expect(getAnimeEpisodePage(1001)).toBe(21);
    expect(getAnimeEpisodePage(1011)).toBe(21);
    expect(getAnimeEpisodePage(1050)).toBe(21);
    expect(getAnimeEpisodePage(1051)).toBe(22);
  });

  it("validates episode jump input against released episodes only", () => {
    expect(validateAnimeEpisodeJump("1011", 1122)).toEqual({
      ok: true,
      episodeNumber: 1011,
      page: 21,
    });
    expect(validateAnimeEpisodeJump(" 007 ", 24)).toEqual({
      ok: true,
      episodeNumber: 7,
      page: 1,
    });

    expect(validateAnimeEpisodeJump("", 1122)).toMatchObject({ ok: false, reason: "empty" });
    expect(validateAnimeEpisodeJump("   ", 1122)).toMatchObject({ ok: false, reason: "empty" });
    expect(validateAnimeEpisodeJump("0", 1122)).toMatchObject({ ok: false, reason: "invalid" });
    expect(validateAnimeEpisodeJump("-5", 1122)).toMatchObject({ ok: false, reason: "invalid" });
    expect(validateAnimeEpisodeJump("10.5", 1122)).toMatchObject({ ok: false, reason: "invalid" });
    expect(validateAnimeEpisodeJump("1011a", 1122)).toMatchObject({ ok: false, reason: "invalid" });
    expect(validateAnimeEpisodeJump("1e3", 1122)).toMatchObject({ ok: false, reason: "invalid" });
    expect(validateAnimeEpisodeJump("1", 0)).toMatchObject({ ok: false, reason: "unreleased" });
    expect(validateAnimeEpisodeJump("1123", 1122)).toEqual({
      ok: false,
      reason: "out_of_range",
      message: "Only episodes 1–1122 have been released.",
    });
    expect(validateAnimeEpisodeJump("2", 1)).toEqual({
      ok: false,
      reason: "out_of_range",
      message: "Only episode 1 has been released.",
    });
  });

  it("derives released episode count from season metadata and loaded episodes", () => {
    expect(getReleasedEpisodeCount({ episodes: 1122 }, [{ num: 50 }])).toBe(1122);
    expect(getReleasedEpisodeCount({ episodes: 0 }, [{ num: 12 }])).toBe(12);
    expect(getReleasedEpisodeCount(null, [])).toBe(0);
  });

  it("remaps anime episode IDs across audio editions without altering metadata", () => {
    const eps: Episode[] = [
      { id: "21:sub:1011", num: 1011, title: "It's Not Okay!", desc: "Onigashima", runtime: "24 min", still: "s.jpg" },
      { id: "21:sub:1012", num: 1012, title: "A Turnaround Move!", desc: "", runtime: "24 min", still: "s2.jpg" },
    ];
    const dubbed = remapAnimeEpisodesAudio(eps, "dub");
    expect(dubbed.map((e) => e.id)).toEqual(["21:dub:1011", "21:dub:1012"]);
    expect(dubbed[0].title).toBe("It's Not Okay!");
    expect(dubbed[0].still).toBe("s.jpg");
  });

  it("persists remembered audio edition in AppSettings while keeping other anime prefs intact", () => {
    const updated = patchAnimePreferencesInSettings(BASE_SETTINGS, { audioEdition: "dub" });
    expect(updated.animeAudioPref).toBe("dub");
    expect(updated.animeProvider).toBe("auto");
    expect(updated.animeSkipIntro).toBe("manual");
    expect(updated.animeSkipOutro).toBe("auto");
    expect(resolveAnimePreferences(updated).audioEdition).toBe("dub");
  });

  it("preserves unavailable audio recovery signals for missing dub/sub streams", () => {
    const noDub = formatAnimePlaybackError("anime: no available dub source for episode 1011", {
      audio: "dub",
      epLabel: "S1 E1011",
    });
    expect(noDub.canSwitchAudio).toBe(true);
    expect(noDub.canSwitchProvider).toBe(true);
    expect(noDub.headline.toLowerCase()).toContain("dub");

    const unreleased = formatAnimePlaybackError("episode is not released for this AniList title", {
      audio: "sub",
    });
    expect(unreleased.canSwitchAudio).toBe(false);
    expect(unreleased.canSwitchProvider).toBe(false);
  });

  it("wires native audio switch event constant and feedback bridge command", async () => {
    expect(MIRROR_EVENTS.NATIVE_PLAYER_AUDIO_SWITCH).toBe("mirror-player-audio-switch");
    const invoke = vi.fn(async (_cmd: string, _args?: Record<string, unknown>) => undefined);
    const transport: MirrorTransport = {
      invoke: <T>(cmd: string, args?: Record<string, unknown>) =>
        invoke(cmd, args) as Promise<T>,
      listen: async () => () => {},
    };
    const api = createMirrorApi(transport);

    await api.setNativeAudioSwitchFeedback({
      audioEdition: "sub",
      errorMessage: "English dub isn't available for this episode",
    });
    expect(invoke).toHaveBeenCalledWith("set_native_audio_switch_feedback", {
      req: {
        audioEdition: "sub",
        errorMessage: "English dub isn't available for this episode",
      },
    });
  });
});
