import { memo, useEffect, useState } from "react";
import { ChevronLeft, ChevronRight, Info, Loader2, Play } from "lucide-react";
import { proxyImg, type Ott, type Slide } from "@mirror/client";
import { OttBadge } from "./OttBadge.tsx";

export interface HeroSpotlightProps {
  slides: Slide[];
  proxyBaseUrl: string;
  onOpenTitle: (ott: Ott, id: string) => void;
  onPlayNow: (ott: Ott, id: string) => Promise<void>;
}

export const HeroSpotlight = memo(function HeroSpotlight({
  slides,
  proxyBaseUrl,
  onOpenTitle,
  onPlayNow,
}: HeroSpotlightProps) {
  const [slideIdx, setSlideIdx] = useState(0);
  const [startingPlayId, setStartingPlayId] = useState<string | null>(null);
  const [isHovered, setIsHovered] = useState(false);
  const [isFocused, setIsFocused] = useState(false);
  const [logoFailed, setLogoFailed] = useState(false);
  const [prefersReducedMotion, setPrefersReducedMotion] = useState(() =>
    typeof window !== "undefined" && typeof window.matchMedia === "function"
      ? window.matchMedia("(prefers-reduced-motion: reduce)").matches
      : false,
  );

  useEffect(() => {
    setSlideIdx(0);
  }, [slides]);

  useEffect(() => {
    if (typeof window === "undefined" || typeof window.matchMedia !== "function") return;
    const mql = window.matchMedia("(prefers-reduced-motion: reduce)");
    setPrefersReducedMotion(mql.matches);
    const onChange = (e: MediaQueryListEvent) => setPrefersReducedMotion(e.matches);
    mql.addEventListener?.("change", onChange);
    return () => mql.removeEventListener?.("change", onChange);
  }, []);

  useEffect(() => {
    if (
      slides.length <= 1 ||
      isHovered ||
      isFocused ||
      startingPlayId !== null ||
      prefersReducedMotion
    ) {
      return;
    }
    const t = setInterval(() => {
      setSlideIdx((i) => (i + 1) % slides.length);
    }, 9000);
    return () => clearInterval(t);
  }, [slides, isHovered, isFocused, startingPlayId, prefersReducedMotion]);

  const activeSlide = slides[slideIdx] ?? slides[0];
  const activeSlideKey = activeSlide
    ? `${activeSlide.ott}:${activeSlide.id}:${activeSlide.logo}`
    : "";

  useEffect(() => {
    setLogoFailed(false);
  }, [activeSlideKey]);

  if (!activeSlide) return null;

  const slideTitle = activeSlide.title?.trim() || "Featured title";
  const resolvedLogo = activeSlide.logo ? proxyImg(proxyBaseUrl, activeSlide.logo) : "";

  const stepSlide = (dir: number) => {
    if (slides.length <= 1) return;
    setSlideIdx((i) => (i + dir + slides.length) % slides.length);
  };

  return (
    <section
      onMouseEnter={() => setIsHovered(true)}
      onMouseLeave={() => setIsHovered(false)}
      onFocus={() => setIsFocused(true)}
      onBlur={(e) => {
        if (!e.currentTarget.contains(e.relatedTarget as Node | null)) {
          setIsFocused(false);
        }
      }}
      className="hero-spotlight relative h-[480px] w-full overflow-hidden bg-[#0c0c10]"
    >
      <img
        key={activeSlide.id}
        src={proxyImg(proxyBaseUrl, activeSlide.img)}
        alt=""
        decoding="async"
        className="animate-hero-img w-full h-full object-cover object-[50%_20%]"
      />
      <div className="absolute inset-0 bg-gradient-to-r from-[#08080a] via-[#08080a]/60 to-transparent" />
      <div className="absolute inset-0 bg-gradient-to-t from-[#08080a] via-[#08080a]/20 to-[#08080a]/35" />

      <div
        key={`copy-${activeSlide.id}`}
        className="animate-hero-copy absolute inset-y-0 left-0 max-w-[580px] px-8 pb-12 pt-24 flex flex-col justify-end gap-4"
      >
        <div className="flex items-center gap-2">
          <OttBadge ott={activeSlide.ott} />
          {activeSlide.rating && (
            <span className="px-1.5 py-0.5 rounded text-[11px] font-mono-num bg-[#08080a]/85 border border-white/[0.1] text-[#d4d4dc]">
              {activeSlide.rating}
            </span>
          )}
        </div>

        {resolvedLogo && !logoFailed ? (
          <img
            src={resolvedLogo}
            alt={slideTitle}
            onError={() => setLogoFailed(true)}
            className="max-h-20 max-w-[340px] object-contain object-left"
          />
        ) : (
          <h1 className="font-display text-[32px] sm:text-[38px] font-bold leading-[1.08] text-[#f4f4f6] tracking-tight line-clamp-2">
            {slideTitle}
          </h1>
        )}

        {activeSlide.desc && (
          <p className="text-[14px] leading-[1.6] text-[#c8c8d2] line-clamp-3 max-w-[54ch]">
            {activeSlide.desc}
          </p>
        )}

        <div className="flex items-center gap-2.5 pt-1">
          <button
            type="button"
            disabled={startingPlayId !== null}
            onClick={async () => {
              const key = `${activeSlide.ott}:${activeSlide.id}`;
              setStartingPlayId(key);
              try {
                await onPlayNow(activeSlide.ott, activeSlide.id);
              } finally {
                setStartingPlayId((curr) => (curr === key ? null : curr));
              }
            }}
            className="btn-press h-10 px-5 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] font-semibold text-[13.5px] flex items-center gap-2 cursor-pointer disabled:opacity-65"
          >
            {startingPlayId === `${activeSlide.ott}:${activeSlide.id}` ? (
              <Loader2 className="h-3.5 w-3.5 animate-spin" />
            ) : (
              <Play className="h-3.5 w-3.5 fill-current translate-x-[1px]" />
            )}
            <span>
              {startingPlayId === `${activeSlide.ott}:${activeSlide.id}`
                ? "Starting…"
                : "Watch now"}
            </span>
          </button>
          <button
            type="button"
            onClick={() => onOpenTitle(activeSlide.ott, activeSlide.id)}
            className="btn-press h-10 px-4 rounded-lg bg-[#14141a]/90 hover:bg-[#1e1e26] border border-white/[0.12] text-[#f4f4f6] font-medium text-[13.5px] flex items-center gap-2 cursor-pointer"
          >
            <Info className="h-3.5 w-3.5" />
            <span>Details</span>
          </button>
        </div>
      </div>

      {slides.length > 1 && (
        <div className="absolute right-8 bottom-12 flex items-center gap-3">
          <div className="flex items-center gap-1.5">
            {slides.map((s, idx) => (
              <button
                key={s.id}
                type="button"
                aria-label={`Slide ${idx + 1}`}
                onClick={() => setSlideIdx(idx)}
                className={`h-1 rounded-full transition-[width,background-color] duration-150 cursor-pointer ${
                  idx === slideIdx ? "w-6 bg-[#f4f4f6]" : "w-1.5 bg-white/30 hover:bg-white/60"
                }`}
              />
            ))}
          </div>

          <div className="flex items-center gap-1 ml-1">
            <button
              type="button"
              onClick={() => stepSlide(-1)}
              aria-label="Previous spotlight"
              className="btn-press h-7.5 w-7.5 rounded-full bg-[#111115]/90 hover:bg-[#1b1b22] border border-white/[0.12] text-[#e4e4ec] flex items-center justify-center cursor-pointer"
            >
              <ChevronLeft className="h-4 w-4" />
            </button>
            <button
              type="button"
              onClick={() => stepSlide(1)}
              aria-label="Next spotlight"
              className="btn-press h-7.5 w-7.5 rounded-full bg-[#111115]/90 hover:bg-[#1b1b22] border border-white/[0.12] text-[#e4e4ec] flex items-center justify-center cursor-pointer"
            >
              <ChevronRight className="h-4 w-4" />
            </button>
          </div>
        </div>
      )}
    </section>
  );
});
