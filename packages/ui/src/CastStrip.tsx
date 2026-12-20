import {
  memo,
  useEffect,
  useId,
  useMemo,
  useRef,
  useState,
} from "react";
import { ChevronLeft, ChevronRight, ChevronDown } from "lucide-react";
import { proxyImg, type TitleDetail } from "@mirror/client";

export interface TitleCastMember {
  name: string;
  photo: string | null;
  character: string | null;
}

export type TitleCastLookupTarget = Pick<
  TitleDetail,
  "id" | "ott" | "type" | "title" | "year"
>;

export type TitleCastFetcher = (
  title: string,
  year: string,
  kind: string,
) => Promise<TitleCastMember[]>;

export interface CastStripProps {
  cast: readonly TitleCastMember[];
  proxyBaseUrl: string;
  title?: string;
  className?: string;
}

const FOCUS_RING =
  "focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/70";

/** Normalizes raw cast payloads, dropping blank names and trimming optional fields. */
export function normalizeTitleCast(
  items: readonly TitleCastMember[] | null | undefined,
): TitleCastMember[] {
  if (!Array.isArray(items) || items.length === 0) return [];
  const normalized: TitleCastMember[] = [];
  for (const item of items) {
    if (!item || typeof item.name !== "string") continue;
    const name = item.name.trim();
    if (!name) continue;
    const photo =
      typeof item.photo === "string" && item.photo.trim()
        ? item.photo.trim()
        : null;
    const character =
      typeof item.character === "string" && item.character.trim()
        ? item.character.trim()
        : null;
    normalized.push({ name, photo, character });
  }
  return normalized;
}

/** Extracts 1–2 uppercase initials for a cast member's portrait fallback. */
export function getCastInitials(name: string): string {
  const parts = name
    .trim()
    .split(/\s+/)
    .map((part) => Array.from(part).find((ch) => /[\p{L}\p{N}]/u.test(ch)) ?? "")
    .filter(Boolean);
  if (parts.length === 0) return "?";
  if (parts.length === 1) return parts[0].toUpperCase();
  return `${parts[0]}${parts[parts.length - 1]}`.toUpperCase();
}

/**
 * Asynchronously resolves cast members for a movie or show detail page.
 * Keyed by title identity so switching titles never shows stale cast entries.
 */
export function useTitleCast(
  detail: TitleCastLookupTarget | null | undefined,
  fetchTitleCast: TitleCastFetcher,
): TitleCastMember[] {
  const [resolved, setResolved] = useState<{
    key: string;
    cast: TitleCastMember[];
  } | null>(null);
  const fetchRef = useRef(fetchTitleCast);
  fetchRef.current = fetchTitleCast;

  const title = detail?.title.trim() ?? "";
  const year = detail?.year.trim() ?? "";
  const kind = detail?.type ?? "";
  const detailKey = detail
    ? `${detail.ott}:${detail.type}:${detail.id}:${title}:${year}`
    : "";

  useEffect(() => {
    if (!detailKey || !title || !kind) return;

    let active = true;
    fetchRef
      .current(title, year, kind)
      .then((items) => {
        if (!active) return;
        setResolved({ key: detailKey, cast: normalizeTitleCast(items) });
      })
      .catch(() => {
        if (!active) return;
        setResolved({ key: detailKey, cast: [] });
      });

    return () => {
      active = false;
    };
  }, [detailKey, kind, title, year]);

  if (!detailKey || !title || !resolved || resolved.key !== detailKey) {
    return [];
  }
  return resolved.cast;
}

function Portrait({ name, src }: { name: string; src: string }) {
  const [failed, setFailed] = useState(false);
  if (!src || failed) {
    return <span aria-hidden="true" className="text-3xl font-semibold text-white/60">{getCastInitials(name)}</span>;
  }
  return (
    <img src={src} alt="" loading="lazy" decoding="async" referrerPolicy="no-referrer"
      onError={() => setFailed(true)} className="w-full h-full object-cover object-top" />
  );
}

const visibilityKey = "mirror.cast.visible";

export const CastStrip = memo(function CastStrip({
  cast, proxyBaseUrl, title = "Cast", className = "",
}: CastStripProps) {
  const members = useMemo(() => normalizeTitleCast(cast), [cast]);
  const [expanded, setExpanded] = useState(() => {
    try { return localStorage.getItem(visibilityKey) !== "false"; }
    catch { return true; }
  });
  const row = useRef<HTMLDivElement>(null);
  const id = useId();
  const toggle = () => {
    setExpanded(!expanded);
    try { localStorage.setItem(visibilityKey, String(!expanded)); }
    catch { /* Keep the control usable when storage is unavailable. */ }
  };
  const scroll = (direction: number) => {
    const el = row.current;
    if (el) el.scrollBy({ left: direction * el.clientWidth * 0.8, behavior: "smooth" });
  };
  if (!members.length) return null;
  return (
    <section className={className}>
      <div className="flex items-center gap-2 mb-3">
        <h2 className="font-display text-xl font-semibold">{title}</h2>
        <button type="button" aria-expanded={expanded} aria-controls={id}
          aria-label={expanded ? "Collapse cast" : "Expand cast"}
          onClick={toggle} className={`ml-auto flex items-center justify-center size-11 text-sm text-white/75 hover:text-white ${FOCUS_RING}`}>
          <ChevronDown size={16} className={expanded ? "rotate-180" : ""} />
        </button>
        {expanded && [-1, 1].map((direction) => (
          <button key={direction} type="button" aria-label={direction < 0 ? "Scroll cast left" : "Scroll cast right"}
            className={`hidden sm:block rounded-full bg-white/5 hover:bg-white/15 p-2 ${FOCUS_RING}`}
            onClick={() => scroll(direction)}>
            {direction < 0 ? <ChevronLeft size={16} /> : <ChevronRight size={16} />}
          </button>
        ))}
      </div>
      {expanded && <div id={id} ref={row} className="flex items-start gap-3 overflow-x-auto snap-x snap-proximity p-1">
        {members.map(({ name, photo, character }, index) => {
          // Commons is public and outside the media proxy's host allowlist.
          const src = photo?.startsWith("https://commons.wikimedia.org/wiki/Special:FilePath/")
            ? photo : proxyImg(proxyBaseUrl, photo ?? "");
          return (
            <div key={name + index} className="shrink-0 snap-start w-24 sm:w-32 [overflow-wrap:anywhere]">
              <span className="grid place-items-center overflow-hidden rounded-xl aspect-[4/5] bg-white/5 border border-white/10">
                <Portrait key={src} src={src} name={name} />
              </span>
              <span className="block mt-2 text-sm font-medium leading-snug">{name}</span>
              {character && <span className="block mt-1 text-xs text-white/60">{character}</span>}
            </div>
          );
        })}
      </div>}
    </section>
  );
});
