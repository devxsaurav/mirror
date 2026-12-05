import { useEffect, useState } from "react";
import { MirrorLogo } from "./MirrorLogo";

interface SplashScreenProps {
  ready: boolean;
  status: string;
}

export function SplashScreen({ ready, status }: SplashScreenProps) {
  const [minElapsed, setMinElapsed] = useState(false);
  const [unmounted, setUnmounted] = useState(false);

  useEffect(() => {
    const t = setTimeout(() => setMinElapsed(true), 480);
    return () => clearTimeout(t);
  }, []);

  const dismissing = ready && minElapsed;

  useEffect(() => {
    if (!dismissing) return;
    const t = setTimeout(() => setUnmounted(true), 280);
    return () => clearTimeout(t);
  }, [dismissing]);

  if (unmounted) return null;

  return (
    <div
      aria-label="Loading Mirror"
      className={`fixed inset-0 z-[100] bg-[#08080a] flex flex-col items-center justify-center select-none transition-[opacity,transform] duration-260 ease-out ${
        dismissing
          ? "opacity-0 scale-[1.015] pointer-events-none"
          : "opacity-100 scale-100"
      }`}
    >
      {/* Restrained warm-amber ambient glow behind the aperture emblem */}
      <div className="relative flex flex-col items-center gap-5">
        <div
          aria-hidden="true"
          className="pointer-events-none absolute -top-10 h-44 w-44 rounded-full opacity-25"
          style={{
            background:
              "radial-gradient(circle, rgba(229, 169, 60, 0.36) 0%, rgba(229, 169, 60, 0) 70%)",
          }}
        />

        <MirrorLogo
          size={68}
          className="relative shadow-[0_14px_40px_rgba(0,0,0,0.75)]"
        />

        <div className="relative flex flex-col items-center gap-1 text-center">
          <h1 className="font-display text-[23px] font-semibold tracking-[-0.03em] text-[#f3f2ee]">
            Mirror
          </h1>
          <p className="text-[12px] text-[#858593] font-medium h-4">
            {status}
          </p>
        </div>

        <div className="relative w-32 h-[2px] rounded-full bg-white/[0.08] overflow-hidden mt-1">
          <div className="splash-bar h-full w-1/2 rounded-full bg-[#e5a93c]" />
        </div>
      </div>
    </div>
  );
}
