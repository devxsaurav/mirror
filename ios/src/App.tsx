import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  computeDownloadsSummary,
  DEFAULT_API_CONFIG,
  DEFAULT_IOS_CAPABILITIES,
  MIRROR_EVENTS,
  parseEpisodeLabelNumbers,
  pickInitialSeasonId,
  resolveWatchProgressMs,
  useAuthStore,
  useCatalogStore,
  useDownloadsStore,
  useLibraryStore,
  useSettingsStore,
  type ActivePlaybackTarget,
  type AppSettings,
  type DownloadRecord,
  type EnqueueDownloadRequest,
  type NativePlayerErrorEvent,
  type NativePlayerProgressEvent,
  type Ott,
  type TokenStatus,
} from "@mirror/client";
import { SplashScreen } from "@mirror/ui";
import { api } from "./api";
import { AppShell } from "./components/AppShell";
import { DownloadsView } from "./components/DownloadsView";
import { HomeView } from "./components/HomeView";
import { OtpModal } from "./components/OtpModal";
import { SearchView } from "./components/SearchView";
import { SettingsView } from "./components/SettingsView";
import { TitleDetailView } from "./components/TitleDetailView";
import { UpNextBanner } from "./components/UpNextBanner";
import {
  buildNativePlayerRequest,
  getOfflineHlsPlaybackUrl,
  getPosterGridColumns,
  isRegularWidth,
  resolveNextEpisodeAfterEnd,
  type MobileTab,
} from "./layout";

const DEFAULT_SETTINGS: AppSettings = {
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
  autoUpdate: false,
  apiConfig: { ...DEFAULT_API_CONFIG },
};

export function App() {
  const boot = useSettingsStore((s) => s.boot);
  const settings = useSettingsStore((s) => s.settings) ?? DEFAULT_SETTINGS;
  const capabilities = useSettingsStore((s) => s.capabilities) ?? DEFAULT_IOS_CAPABILITIES;
  const cacheStats = useSettingsStore((s) => s.cacheStats);

  const ott = useCatalogStore((s) => s.ott);
  const homes = useCatalogStore((s) => s.homes);
  const loadingHome = useCatalogStore((s) => s.loadingHome);
  const homeError = useCatalogStore((s) => s.homeError);
  const detailTarget = useCatalogStore((s) => s.detailTarget);
  const discoverShelves = useCatalogStore((s) => s.discoverShelves);
  const setOtt = useCatalogStore((s) => s.setOtt);
  const openDetail = useCatalogStore((s) => s.openDetail);
  const closeDetail = useCatalogStore((s) => s.closeDetail);

  const continueWatching = useLibraryStore((s) => s.continueWatching);
  const watchlist = useLibraryStore((s) => s.watchlist);
  const progressSyncVersion = useLibraryStore((s) => s.progressSyncVersion);

  const downloads = useDownloadsStore((s) => s.downloads);

  const tokenStatus = useAuthStore((s) => s.tokenStatus);
  const otpOpen = useAuthStore((s) => s.otpOpen);

  const [activeTab, setActiveTab] = useState<MobileTab>("home");
  const [viewportWidth, setViewportWidth] = useState<number>(() =>
    typeof window !== "undefined" ? window.innerWidth : 390,
  );
  const [upNextTarget, setUpNextTarget] = useState<ActivePlaybackTarget | null>(null);
  const [toast, setToast] = useState<string | null>(null);

  const activePlaybackRef = useRef<ActivePlaybackTarget | null>(null);
  const lastPositionMsRef = useRef<number>(0);
  const handlingNoTokenRef = useRef<boolean>(false);
  const toastTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  const isRegular = isRegularWidth(viewportWidth);
  const searchColumns = getPosterGridColumns(viewportWidth, Boolean(detailTarget));

  const showToast = useCallback((msg: string) => {
    setToast(msg);
    if (toastTimerRef.current) clearTimeout(toastTimerRef.current);
    toastTimerRef.current = setTimeout(() => {
      toastTimerRef.current = null;
      setToast(null);
    }, 2600);
  }, []);

  useEffect(() => {
    const onResize = () => setViewportWidth(window.innerWidth);
    window.addEventListener("resize", onResize);
    return () => {
      window.removeEventListener("resize", onResize);
      if (toastTimerRef.current) clearTimeout(toastTimerRef.current);
    };
  }, []);

  // Bootstrap stores and capabilities
  useEffect(() => {
    let cancelled = false;
    Promise.all([api.getBootstrap(), useSettingsStore.getState().loadCapabilities(api)])
      .then(([info]) => {
        if (cancelled) return;
        useSettingsStore.getState().applyBootstrap(info);
        useAuthStore.getState().setTokenStatus(info.tokenStatus);
        void useCatalogStore.getState().loadHome(useCatalogStore.getState().ott, false, api);
        void useLibraryStore.getState().refreshLibrary(api);
        void useDownloadsStore.getState().loadDownloads(api);
        if (info.settings.smartRecommendations) {
          void useCatalogStore.getState().loadDiscoverShelves(api);
        }
      })
      .catch((e) => {
        if (!cancelled) showToast(`Startup failed: ${String(e)}`);
      });

    return () => {
      cancelled = true;
    };
  }, [showToast]);

  const offlineByContentKey = useMemo(() => {
    const map = new Map<string, string>();
    for (const d of downloads) {
      if (d.status === "completed" && d.fileExists) {
        map.set(`${d.ott}:${d.contentId}`, d.id);
      }
    }
    return map;
  }, [downloads]);

  const launchNativePlayback = useCallback(
    async (rawTarget: ActivePlaybackTarget) => {
      const proxyBaseUrl = useSettingsStore.getState().boot?.proxyBaseUrl ?? "";
      const currentSettings = useSettingsStore.getState().settings ?? DEFAULT_SETTINGS;
      setUpNextTarget(null);
      handlingNoTokenRef.current = false;

      // Reconcile resume target from SQLite (matching Android/Desktop resume semantics)
      let target = rawTarget;
      try {
        const { seasonNum, episodeNum } = parseEpisodeLabelNumbers(rawTarget.epLabel);
        const resolved = await api.resolveResumeTarget({
          ott: rawTarget.ott,
          titleId: rawTarget.titleId,
          isOffline: Boolean(rawTarget.offlineDownloadId),
          fallbackStillUrl: rawTarget.backdrop || rawTarget.poster,
          intentTarget: {
            contentId: rawTarget.contentId,
            seasonId: rawTarget.seasonId,
            seasonNum,
            episodeNum,
            episodeTitle: rawTarget.epTitle,
            stillUrl: rawTarget.backdrop || rawTarget.poster,
            startPositionMs: Math.round((rawTarget.startSec || 0) * 1000),
            isSeries: Boolean(rawTarget.seasonId || rawTarget.epLabel),
          },
        });
        target = {
          ...rawTarget,
          contentId: resolved.contentId || rawTarget.contentId,
          seasonId: resolved.seasonId || rawTarget.seasonId,
          epTitle: resolved.episodeTitle || rawTarget.epTitle,
          startSec: resolved.startPositionMs / 1000,
        };
      } catch {
        // Fallback to raw target if resume lookup fails
      }

      let streamUrl: string;
      if (target.offlineDownloadId) {
        streamUrl = getOfflineHlsPlaybackUrl(proxyBaseUrl, target.offlineDownloadId);
      } else {
        try {
          const session = await api.resolvePlayback(target.ott, target.contentId);
          streamUrl = session.proxyMasterUrl;
        } catch (err) {
          const msg = String(err);
          if (msg.includes("NO_TOKEN")) {
            useAuthStore.getState().openOtp(() => {
              void launchNativePlayback(target);
            });
            return;
          }
          showToast(`Playback failed: ${msg}`);
          return;
        }
      }

      activePlaybackRef.current = target;
      lastPositionMsRef.current = Math.round((target.startSec || 0) * 1000);

      try {
        const req = buildNativePlayerRequest(target, streamUrl, proxyBaseUrl, currentSettings);
        await api.openNativePlayer(req);
      } catch (err) {
        activePlaybackRef.current = null;
        showToast(`Could not open native player: ${String(err)}`);
      }
    },
    [showToast],
  );

  const handlePlayHeroNow = useCallback(
    async (targetOtt: Ott, id: string) => {
      try {
        const bundle = await api.getTitle(targetOtt, id);
        const { detail } = bundle;
        if (detail.type === "movie") {
          const prog = bundle.progress[detail.id];
          const startSec = prog ? resolveWatchProgressMs(prog).positionMs / 1000 : 0;
          await launchNativePlayback({
            ott: targetOtt,
            titleId: detail.id,
            contentId: detail.id,
            seasonId: "",
            title: detail.title,
            epLabel: "",
            epTitle: "",
            poster: detail.poster,
            backdrop: detail.backdrop || detail.poster,
            startSec,
            offlineDownloadId: offlineByContentKey.get(`${targetOtt}:${detail.id}`),
            trackPref: bundle.trackPref,
            skipRange: bundle.skipRange,
          });
          return;
        }

        const seasonId = pickInitialSeasonId(detail.seasons, bundle.progress, detail.seasonId);
        const selectedSeason = detail.seasons.find((s) => s.id === seasonId) ?? null;
        const eps =
          seasonId === detail.seasonId && detail.episodes
            ? detail.episodes.items
            : seasonId
              ? (await api.getSeason(targetOtt, seasonId, 1)).items
              : [];

        const cta = await api.resolveSeriesPrimaryCta({
          ott: targetOtt,
          titleId: detail.id,
          selectedSeason,
          episodes: eps,
          defaultStillUrl: detail.backdrop || detail.poster,
        });

        if (cta) {
          await launchNativePlayback({
            ott: targetOtt,
            titleId: detail.id,
            contentId: cta.contentId,
            seasonId: cta.seasonId,
            title: detail.title,
            epLabel: `S${cta.seasonNum} E${cta.episodeNum}`,
            epTitle: cta.episodeTitle,
            poster: detail.poster,
            backdrop: cta.stillUrl || detail.backdrop || detail.poster,
            startSec: cta.startPositionMs / 1000,
            offlineDownloadId: offlineByContentKey.get(`${targetOtt}:${cta.contentId}`),
            trackPref: bundle.trackPref,
            skipRange: bundle.skipRange,
          });
        } else {
          openDetail(targetOtt, id);
        }
      } catch (e) {
        showToast(`Failed to start playback: ${String(e)}`);
      }
    },
    [launchNativePlayback, offlineByContentKey, openDetail, showToast],
  );

  // Subscribe to core + native player events (including NO_TOKEN recovery & Up Next)
  useEffect(() => {
    const unlisteners: Array<() => void> = [];
    let disposed = false;

    const triggerNoTokenRecovery = () => {
      if (handlingNoTokenRef.current) return;
      handlingNoTokenRef.current = true;
      const resumeTarget = activePlaybackRef.current;
      const resumeSec = Math.max(0, lastPositionMsRef.current / 1000);
      void api.closeNativePlayer().catch(() => {});
      useAuthStore.getState().openOtp(
        resumeTarget
          ? () => {
              handlingNoTokenRef.current = false;
              void launchNativePlayback({ ...resumeTarget, startSec: resumeSec });
            }
          : null,
      );
    };

    const register = async () => {
      const subs = await Promise.all([
        api.listen<DownloadRecord>(MIRROR_EVENTS.DOWNLOAD_UPDATED, (rec) => {
          useDownloadsStore.getState().upsertDownload(rec);
        }),
        api.listen<unknown>(MIRROR_EVENTS.PROGRESS_UPDATED, () => {
          useLibraryStore.getState().bumpProgressSync();
          void useLibraryStore.getState().refreshLibrary(api);
        }),
        api.listen<unknown>(MIRROR_EVENTS.PROXY_NO_TOKEN, () => {
          triggerNoTokenRecovery();
        }),
        api.listen<NativePlayerProgressEvent>(MIRROR_EVENTS.NATIVE_PLAYER_PROGRESS, (ev) => {
          if (ev.positionMs > 0) {
            lastPositionMsRef.current = ev.positionMs;
          }
        }),
        api.listen<NativePlayerErrorEvent>(MIRROR_EVENTS.NATIVE_PLAYER_ERROR, (ev) => {
          if (ev.code === "NO_TOKEN" || ev.statusCode === 401) {
            triggerNoTokenRecovery();
          } else if (ev.message) {
            showToast(`Playback error: ${ev.message}`);
          }
        }),
        api.listen<unknown>(MIRROR_EVENTS.NATIVE_PLAYER_ENDED, async () => {
          const finished = activePlaybackRef.current;
          await api.closeNativePlayer().catch(() => {});
          await useLibraryStore.getState().refreshLibrary(api);
          useLibraryStore.getState().bumpProgressSync();
          if (finished) {
            const cw = useLibraryStore.getState().continueWatching;
            const next = resolveNextEpisodeAfterEnd(finished, cw, offlineByContentKey);
            if (next) {
              setUpNextTarget(next);
            }
          }
        }),
        api.listen<unknown>(MIRROR_EVENTS.NATIVE_PLAYER_CLOSED, () => {
          activePlaybackRef.current = null;
          void useLibraryStore.getState().refreshLibrary(api);
          useLibraryStore.getState().bumpProgressSync();
        }),
      ]);

      if (disposed) {
        subs.forEach((u) => u());
      } else {
        unlisteners.push(...subs);
      }
    };

    void register();
    return () => {
      disposed = true;
      unlisteners.forEach((u) => u());
    };
  }, [launchNativePlayback, offlineByContentKey, showToast]);

  const handleSelectOtt = useCallback(
    (nextOtt: Ott) => {
      setOtt(nextOtt);
      void useCatalogStore.getState().loadHome(nextOtt, false, api);
    },
    [setOtt],
  );

  const handleEnqueueDownload = useCallback(
    async (req: EnqueueDownloadRequest) => {
      try {
        await useDownloadsStore.getState().enqueueDownload(req, api);
        showToast(`Queued ${req.epLabel ? `${req.title} ${req.epLabel}` : req.title}`);
      } catch (err) {
        const msg = String(err);
        if (msg.includes("NO_TOKEN")) {
          useAuthStore.getState().openOtp(() => {
            void handleEnqueueDownload(req);
          });
          return;
        }
        showToast(msg);
      }
    },
    [showToast],
  );

  const handleOtpSuccess = useCallback(
    (status: TokenStatus) => {
      const pending = useAuthStore.getState().completeOtp(status);
      handlingNoTokenRef.current = false;
      showToast("Playback verified");
      void useDownloadsStore.getState().loadDownloads(api);
      if (pending) pending();
    },
    [showToast],
  );

  const downloadsSummary = useMemo(() => computeDownloadsSummary(downloads), [downloads]);

  if (!boot) {
    return <SplashScreen ready={false} status="Starting Mirror…" />;
  }

  const detailNode = detailTarget ? (
    <TitleDetailView
      ott={detailTarget.ott}
      titleId={detailTarget.id}
      proxyBaseUrl={boot.proxyBaseUrl}
      settings={settings}
      capabilities={capabilities}
      downloads={downloads}
      progressSyncVersion={progressSyncVersion}
      onBack={closeDetail}
      onOpenTitle={openDetail}
      onPlay={(t) => void launchNativePlayback(t)}
      onEnqueueDownload={handleEnqueueDownload}
      onPauseDownload={(id) => useDownloadsStore.getState().pauseDownload(id, api)}
      onResumeDownload={async (id) => {
        try {
          await useDownloadsStore.getState().resumeDownload(id, api);
        } catch (err) {
          if (String(err).includes("NO_TOKEN")) {
            useAuthStore.getState().openOtp(() => {
              void useDownloadsStore.getState().resumeDownload(id, api);
            });
          } else {
            showToast(String(err));
          }
        }
      }}
      onWatchlistChanged={() => void useLibraryStore.getState().refreshLibrary(api)}
      onProgressChanged={() => {
        useLibraryStore.getState().bumpProgressSync();
        void useLibraryStore.getState().refreshLibrary(api);
      }}
      onToast={showToast}
    />
  ) : null;

  const activeView = (() => {
    if (!isRegular && detailNode) {
      return detailNode;
    }

    switch (activeTab) {
      case "home":
        return (
          <HomeView
            ott={ott}
            onSelectOtt={handleSelectOtt}
            home={homes[ott] ?? null}
            loading={loadingHome}
            error={homeError}
            proxyBaseUrl={boot.proxyBaseUrl}
            continueWatching={continueWatching}
            watchlist={watchlist}
            discoverShelves={discoverShelves}
            isRegular={isRegular}
            onRefresh={async () => {
              await Promise.all([
                useCatalogStore.getState().loadHome(ott, true, api),
                useLibraryStore.getState().refreshLibrary(api),
              ]);
            }}
            onOpenTitle={openDetail}
            onPrefetchTitle={(o, id) => void api.prefetchTitle(o, id)}
            onPlayTarget={(t) => void launchNativePlayback(t)}
            onPlayHeroNow={handlePlayHeroNow}
            onRemoveContinueWatching={(o, id) =>
              void useLibraryStore.getState().removeContinueWatching(o, id, api)
            }
          />
        );
      case "search":
        return (
          <SearchView
            proxyBaseUrl={boot.proxyBaseUrl}
            columns={searchColumns}
            onOpenTitle={openDetail}
          />
        );
      case "downloads":
        return (
          <DownloadsView
            downloads={downloads}
            continueWatching={continueWatching}
            proxyBaseUrl={boot.proxyBaseUrl}
            onPlayOffline={(t) => void launchNativePlayback(t)}
            onPause={(id) => void useDownloadsStore.getState().pauseDownload(id, api)}
            onResume={(id) =>
              void useDownloadsStore
                .getState()
                .resumeDownload(id, api)
                .catch((e) => {
                  if (String(e).includes("NO_TOKEN")) {
                    useAuthStore.getState().openOtp(() => {
                      void useDownloadsStore.getState().resumeDownload(id, api);
                    });
                  } else {
                    showToast(String(e));
                  }
                })
            }
            onCancel={(id) => void useDownloadsStore.getState().cancelDownload(id, api)}
            onDelete={(id) =>
              void useDownloadsStore
                .getState()
                .deleteDownload(id, true, api)
                .then(() => showToast("Download deleted"))
            }
            onOpenOtp={() => useAuthStore.getState().openOtp(null)}
          />
        );
      case "settings":
        return (
          <SettingsView
            version={boot.currentVersion}
            settings={settings}
            capabilities={capabilities}
            tokenStatus={tokenStatus}
            cacheStats={cacheStats}
            downloadsBytes={downloadsSummary.totalBytes}
            onSaveSettings={async (next) => {
              await useSettingsStore.getState().saveSettings(next, api);
            }}
            onClearCaches={async () => {
              await useSettingsStore.getState().clearCaches(api);
              showToast("Caches cleared");
            }}
            onOpenOtp={() => useAuthStore.getState().openOtp(null)}
            onToast={showToast}
          />
        );
    }
  })();

  return (
    <>
      <AppShell
        activeTab={activeTab}
        onSelectTab={(tab) => {
          setActiveTab(tab);
          if (!isRegular) closeDetail();
        }}
        isRegular={isRegular}
        activeDownloadsCount={downloadsSummary.activeQueue.length}
        hasToken={tokenStatus.hasToken}
        onOpenOtp={() => useAuthStore.getState().openOtp(null)}
        splitDetail={isRegular ? detailNode : undefined}
      >
        {activeView}
      </AppShell>

      {upNextTarget && (
        <UpNextBanner
          nextTarget={upNextTarget}
          proxyBaseUrl={boot.proxyBaseUrl}
          autoNext={settings.autoNext}
          onPlayNow={(t) => void launchNativePlayback(t)}
          onDismiss={() => setUpNextTarget(null)}
        />
      )}

      <OtpModal
        open={otpOpen}
        onClose={() => {
          handlingNoTokenRef.current = false;
          useAuthStore.getState().closeOtp();
        }}
        onSuccess={handleOtpSuccess}
      />

      {toast && (
        <div
          role="status"
          aria-live="polite"
          className="animate-toast fixed left-1/2 bottom-[calc(72px+env(safe-area-inset-bottom,0px))] md:bottom-6 z-50 px-4 py-2.5 rounded-full bg-[#1a1a22] border border-white/[0.14] text-[13px] text-[#f4f4f6] shadow-xl max-w-[90vw] truncate"
        >
          {toast}
        </div>
      )}
    </>
  );
}
