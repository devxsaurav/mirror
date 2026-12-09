import type { DetailFact } from "@mirror/client";

export interface DetailFactsProps {
  facts: DetailFact[];
  className?: string;
}

export function DetailFacts({ facts, className = "" }: DetailFactsProps) {
  if (facts.length === 0) return null;
  return (
    <aside className={`space-y-3 text-[12.5px] ${className}`}>
      {facts.map((d) => (
        <div key={d.key}>
          <span className="text-[#858593] block mb-0.5">{d.key}</span>
          <span className="text-[#d4d4dc] line-clamp-2">{d.value}</span>
        </div>
      ))}
    </aside>
  );
}

export interface GenrePillsProps {
  genres: string[];
}

export function GenrePills({ genres }: GenrePillsProps) {
  if (genres.length === 0) return null;
  return (
    <div className="flex flex-wrap items-center gap-1.5">
      {genres.map((g) => (
        <span
          key={g}
          className="px-2.5 py-0.5 rounded-full text-[11.5px] bg-white/[0.06] text-[#c8c8d2]"
        >
          {g}
        </span>
      ))}
    </div>
  );
}
