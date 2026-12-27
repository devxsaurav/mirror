export const AVATAR_IDS = [
  "fox", "owl", "cat", "bear",
  "planet", "rocket", "moon", "alien",
  "popcorn", "camera", "ticket", "glasses",
] as const;

export const NAME_SUGGESTIONS = ["Me", "Family", "Guest", "Movie Night", "Weekend"];
export const MAX_NAME_LENGTH = 40;

export function normalizeName(name: string): string {
  return name.trim().replace(/\s+/g, " ").toLocaleLowerCase();
}

export function nameProblem(name: string, taken: string[]): string | null {
  const key = normalizeName(name);
  if (!key) return "Enter a name";
  if (taken.some((other) => normalizeName(other) === key)) return "That name is already used";
  return null;
}

export function suggestedNames(taken: string[]): string[] {
  const used = new Set(taken.map(normalizeName));
  return NAME_SUGGESTIONS.filter((name) => !used.has(normalizeName(name)));
}

export function unusedAvatar(taken: string[]): string {
  return AVATAR_IDS.find((id) => !taken.includes(id)) ?? AVATAR_IDS[0];
}
