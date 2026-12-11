import type { ReactNode } from "react";
import { Download, Home, KeyRound, Search, Settings } from "lucide-react";
import { MirrorLogo } from "@mirror/ui";
import type { MobileTab } from "../layout";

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

const NAV_ITEMS: { id: MobileTab; label: string; icon: typeof Home }[] = [
  { id: "home", label: "Home", icon: Home },
  { id: "search", label: "Search", icon: Search },
  { id: "downloads", label: "Downloads", icon: Download },
  { id: "settings", label: "Settings", icon: Settings },
];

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
              return (
                <button
                  key={id}
                  type="button"
                  onClick={() => onSelectTab(id)}
                  aria-current={active ? "page" : undefined}
                  className={`btn-press w-full min-h-[44px] px-3 rounded-xl flex items-center justify-between text-[14px] font-medium cursor-pointer ${
                    active
                      ? "bg-white/[0.1] text-[#f4f4f6]"
                      : "text-[#9b9ba8] hover:text-[#f4f4f6] hover:bg-white/[0.04]"
                  }`}
                >
                  <span className="flex items-center gap-3">
                    <Icon className="h-4.5 w-4.5" />
                    <span>{label}</span>
                  </span>
                  {id === "downloads" && activeDownloadsCount > 0 && (
                    <span className="font-mono-num text-[11px] px-1.5 py-0.5 rounded-full bg-[#e5a93b]/20 text-[#e5a93b]">
                      {activeDownloadsCount}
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
              className="btn-press w-full min-h-[44px] px-3 rounded-xl bg-[#111115] border border-white/[0.08] flex items-center gap-2.5 text-[12.5px] text-[#d4d4dc] cursor-pointer"
            >
              <KeyRound className={`h-4 w-4 ${hasToken ? "text-emerald-400" : "text-[#e5a93b]"}`} />
              <span className="truncate">{hasToken ? "Session verified" : "Verify playback"}</span>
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
        className="ios-tab-bar shrink-0 border-t border-white/[0.08] grid grid-cols-4 px-2 pt-1.5"
      >
        {NAV_ITEMS.map(({ id, label, icon: Icon }) => {
          const active = activeTab === id;
          return (
            <button
              key={id}
              type="button"
              onClick={() => onSelectTab(id)}
              aria-current={active ? "page" : undefined}
              className={`btn-press min-h-[48px] flex flex-col items-center justify-center gap-0.5 rounded-lg cursor-pointer relative ${
                active ? "text-[#f4f4f6]" : "text-[#838391]"
              }`}
            >
              <span className="relative">
                <Icon className="h-5 w-5" strokeWidth={active ? 2.2 : 1.8} />
                {id === "downloads" && activeDownloadsCount > 0 && (
                  <span className="absolute -top-1 -right-2.5 font-mono-num text-[9.5px] font-semibold px-1 rounded-full bg-[#e5a93b] text-[#08080a] leading-[14px]">
                    {activeDownloadsCount}
                  </span>
                )}
              </span>
              <span className="text-[10.5px] font-medium leading-tight">{label}</span>
            </button>
          );
        })}
      </nav>
    </div>
  );
}
