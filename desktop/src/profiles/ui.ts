export const primaryButton =
  "btn-press h-9 px-4 rounded-lg bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] text-[13px] font-semibold cursor-pointer disabled:opacity-40 disabled:cursor-default";
export const quietButton =
  "btn-press h-9 px-4 rounded-lg bg-white/[0.07] hover:bg-white/[0.12] text-[var(--ink-primary)] text-[13px] font-medium cursor-pointer disabled:opacity-40 disabled:cursor-default";
export const dangerButton =
  "btn-press h-9 px-4 rounded-lg bg-rose-500/20 hover:bg-rose-500/30 border border-rose-400/40 text-rose-100 text-[13px] font-semibold cursor-pointer disabled:opacity-40 disabled:cursor-default";
export const field =
  "input-shell h-10 w-full rounded-lg border border-[var(--hairline)] bg-[var(--surface-inset)] px-3 text-[14px] text-[var(--ink-primary)] placeholder:text-[var(--ink-muted)]";

export const digits = (value: string) => value.replace(/\D/g, "").slice(0, 4);
