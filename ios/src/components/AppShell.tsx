import type { ReactNode } from "react";
import { Compass, Download, Home, KeyRound, Search, Settings } from "lucide-react";
import { MirrorLogo } from "@mirror/ui";
import { PRIMARY_MOBILE_TABS, type MobileTab } from "../layout";

interface AppShellProps {
  activeTab: MobileTab;
  onSelectTab: (tab: MobileTab) => void;
  isRegular: boolean;
  activeDownloadsCount: number;
  hasToken: boolean;
  onOpenOtp: () => void;
  children: ReactNode;
  splitDetail?: ReactNode;
}

const NAV_META: Record<MobileTab, { label: string; icon: typeof Home }> = {
  home: { label: "Home", icon: Home },
  explore: { label: "Movies", icon: Compass },
  search: { label: "Search", icon: Search },
  downloads: { label: "Downloads", icon: Download },
  settings: { label: "Settings", icon: Settings },
};

const NAV_ITEMS: { id: MobileTab; label: string; icon: typeof Home }[] = PRIMARY_MOBILE_TABS.map(
  (id) => ({
    id,
    label: NAV_META[id].label,
    icon: NAV_META[id].icon,
  }),
);

const FOCUS_RING =
  "focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60";

export function AppShell({
  activeTab,
  onSelectTab,
  isRegular,
  activeDownloadsCount,
  hasToken,
  onOpenOtp,
  children,
  splitDetail,
}: AppShellProps) {
  if (isRegular) {
    return (
      <div className="h-full w-full flex bg-[#08080a] text-[#f4f4f6] overflow-hidden">
        <aside className="w-[224px] shrink-0 bg-[#0b0b0e] border-r border-white/[0.065] flex flex-col pt-safe pb-safe pl-safe">
          <div className="px-4 py-4 flex items-center gap-2.5 border-b border-white/[0.06]">
            <MirrorLogo className="h-7 w-7 shrink-0" />
            <span className="font-display text-[17px] font-semibold tracking-tight text-[#f4f4f6]">
              Mirror
            </span>
          </div>

          <nav aria-label="Primary" className="flex-1 overflow-y-auto px-2.5 py-3 space-y-1">
            {NAV_ITEMS.map(({ id, label, icon: Icon }) => {
              const active = activeTab === id;
              const badgeCount = id === "downloads" && activeDownloadsCount > 0 ? activeDownloadsCount : 0;
              return (
                <button
                  key={id}
                  type="button"
                  onClick={() => onSelectTab(id)}
                  aria-current={active ? "page" : undefined}
                  aria-label={badgeCount > 0 ? `${label}, ${badgeCount} active` : undefined}
                  className={`btn-press w-full min-h-[44px] px-3 rounded-xl flex items-center justify-between text-[14px] font-medium cursor-pointer ${FOCUS_RING} ${
                    active
                      ? "bg-white/[0.1] text-[#f4f4f6]"
                      : "text-[#9b9ba8] hover:text-[#f4f4f6] hover:bg-white/[0.04]"
                  }`}
                >
                  <span className="flex items-center gap-3">
                    <Icon className="h-4.5 w-4.5" aria-hidden="true" />
                    <span>{label}</span>
                  </span>
                  {badgeCount > 0 && (
                    <span
                      aria-hidden="true"
                      className="tabular-nums text-[11px] font-medium px-1.5 py-0.5 rounded-full bg-[#e5a93b]/20 text-[#e5a93b]"
                    >
                      {badgeCount}
                    </span>
                  )}
                </button>
              );
            })}
          </nav>

          <div className="p-3 border-t border-white/[0.06]">
            <button
              type="button"
              onClick={onOpenOtp}
              className={`btn-press w-full min-h-[44px] px-3 rounded-xl bg-[#111115] border border-white/[0.08] flex items-center gap-2.5 text-[12.5px] text-[#d4d4dc] cursor-pointer ${FOCUS_RING}`}
            >
              <KeyRound
                className={`h-4 w-4 shrink-0 ${hasToken ? "text-emerald-400" : "text-[#e5a93b]"}`}
                aria-hidden="true"
              />
              <span className="truncate">{hasToken ? "Verified" : "Verify playback"}</span>
            </button>
          </div>
        </aside>

        <main className="flex-1 min-w-0 h-full flex overflow-hidden pr-safe">
          <div className={splitDetail ? "w-[48%] min-w-0 border-r border-white/[0.065] h-full overflow-hidden" : "flex-1 min-w-0 h-full overflow-hidden"}>
            {children}
          </div>
          {splitDetail && (
            <div className="flex-1 min-w-0 h-full overflow-hidden bg-[#08080a]">
              {splitDetail}
            </div>
          )}
        </main>
      </div>
    );
  }

  return (
    <div className="h-full w-full flex flex-col bg-[#08080a] text-[#f4f4f6] overflow-hidden">
      <main className="flex-1 min-h-0 overflow-hidden relative">{children}</main>

      <nav
        aria-label="Primary"
        className="ios-tab-bar shrink-0 border-t border-white/[0.08] grid grid-cols-5 pl-[calc(6px+env(safe-area-inset-left,0px))] pr-[calc(6px+env(safe-area-inset-right,0px))] pt-1.5"
      >
        {NAV_ITEMS.map(({ id, label, icon: Icon }) => {
          const active = activeTab === id;
          const badgeCount = id === "downloads" && activeDownloadsCount > 0 ? activeDownloadsCount : 0;
          return (
            <button
              key={id}
              type="button"
              onClick={() => onSelectTab(id)}
              aria-current={active ? "page" : undefined}
              aria-label={badgeCount > 0 ? `${label}, ${badgeCount} active` : undefined}
              className={`btn-press min-h-[48px] min-w-0 px-0.5 flex flex-col items-center justify-center gap-0.5 rounded-lg cursor-pointer relative ${FOCUS_RING} ${
                active ? "text-[#f4f4f6]" : "text-[#838391]"
              }`}
            >
              <span className="relative" aria-hidden="true">
                <Icon className="h-5 w-5" strokeWidth={active ? 2.2 : 1.8} />
                {badgeCount > 0 && (
                  <span className="absolute -top-1 -right-2.5 tabular-nums text-[9.5px] font-semibold px-1 rounded-full bg-[#e5a93b] text-[#08080a] leading-[14px]">
                    {badgeCount}
                  </span>
                )}
              </span>
              <span className="text-[10px] font-medium leading-tight truncate max-w-full">
                {label}
              </span>
            </button>
          );
        })}
      </nav>
    </div>
  );
}
