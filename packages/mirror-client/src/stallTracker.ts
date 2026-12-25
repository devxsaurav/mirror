/** Buffering allowed within the window before a lower quality is worth the switch. */
const LIMIT_MS = 8_000;
const WINDOW_MS = 60_000;
/** Jumping to a new position legitimately takes a while on slow hosts. */
const SEEK_LIMIT_MS = 12_000;
/** Buffering this share of the time means the next quality down would struggle too. */
const SEVERE_SHARE = 0.35;

/**
 * Decides when a stream that can't adapt by itself should drop to a lower quality.
 * Call `tick` regularly while the player is meant to be playing. Mirrors `StallTracker.kt`.
 */
export class StallTracker {
  private stalls: { at: number; ms: number }[] = [];
  private since: number | null = null;
  private startedAt: number | null = null;
  private seeking = false;

  /** Call when a new file is opened. Its first load is never counted as a stall. */
  reset(): void {
    this.stalls = [];
    this.since = null;
    this.startedAt = null;
    this.seeking = false;
  }

  onSeek(): void {
    this.seeking = true;
    this.since = null;
  }

  /** How many qualities to step down now: 0, 1, or 2 when the connection is far too slow. */
  tick(buffering: boolean, now: number): 0 | 1 | 2 {
    if (!buffering) {
      if (this.since !== null && !this.seeking) this.stalls.push({ at: now, ms: now - this.since });
      this.since = null;
      this.seeking = false;
      this.startedAt ??= now;
      return 0;
    }
    if (this.startedAt === null) return 0;
    this.since ??= now;
    const current = now - this.since;
    if (this.seeking) return current >= SEEK_LIMIT_MS ? 1 : 0;
    this.stalls = this.stalls.filter((s) => now - s.at < WINDOW_MS);
    const stalled = this.stalls.reduce((sum, s) => sum + s.ms, current);
    if (stalled < LIMIT_MS) return 0;
    return stalled / Math.min(now - this.startedAt, WINDOW_MS) >= SEVERE_SHARE ? 2 : 1;
  }
}
