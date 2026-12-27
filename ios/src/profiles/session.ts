/** Ties asynchronous work to the profile session that started it. */
let generation = 0;
const flushers = new Set<() => Promise<void>>();

export const sessionGeneration = () => generation;

/** Call when the visible viewer changes: replies to earlier requests are then dropped. */
export function invalidateSession(): void {
  generation += 1;
}

/**
 * A reply that arrives after a switch never settles, so no continuation can write an outgoing
 * viewer's data into the next viewer's screens.
 */
export function guardSession<T>(request: Promise<T>): Promise<T> {
  const owner = generation;
  return new Promise<T>((resolve, reject) => {
    request.then(
      (value) => {
        if (owner === generation) resolve(value);
      },
      (error) => {
        if (owner === generation) reject(error);
      },
    );
  });
}

/** Registers writes that must land for the outgoing viewer before their session ends. */
export function onSessionFlush(flush: () => Promise<void>): () => void {
  flushers.add(flush);
  return () => flushers.delete(flush);
}

export async function flushSession(): Promise<void> {
  await Promise.allSettled([...flushers].map((flush) => flush()));
}
