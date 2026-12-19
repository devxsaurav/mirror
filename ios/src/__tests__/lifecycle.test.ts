import { describe, expect, it, vi } from "vitest";

const invokeMock = vi.fn(async (_command: string, _args?: Record<string, unknown>) => undefined);
const listenMock = vi.fn(async (_event: string, _handler: unknown) => () => {});

vi.mock("@tauri-apps/api/core", () => ({
  invoke: (command: string, args?: Record<string, unknown>) => invokeMock(command, args),
}));

vi.mock("@tauri-apps/api/event", () => ({
  listen: (event: string, handler: unknown) => listenMock(event, handler),
}));

import { registerListenersSafely, syncWidgets } from "../api.ts";

describe("iOS lifecycle and listener safety helpers", () => {
  it("retains and cleans up successful listeners even if one registration rejects", async () => {
    const unsubA = vi.fn();
    const unsubB = vi.fn();

    const active = await registerListenersSafely(
      [
        Promise.resolve(unsubA),
        Promise.reject(new Error("boom")),
        Promise.resolve(unsubB),
      ],
      () => false,
    );

    expect(active).toHaveLength(2);
    active.forEach((u) => u());
    expect(unsubA).toHaveBeenCalledTimes(1);
    expect(unsubB).toHaveBeenCalledTimes(1);
  });

  it("immediately unsubscribes fulfilled listeners if disposed before registration settles", async () => {
    const unsubA = vi.fn();
    const unsubB = vi.fn();

    const active = await registerListenersSafely(
      [Promise.resolve(unsubA), Promise.resolve(unsubB)],
      () => true,
    );

    expect(active).toHaveLength(0);
    expect(unsubA).toHaveBeenCalledTimes(1);
    expect(unsubB).toHaveBeenCalledTimes(1);
  });

  it("forwards force flag to sync_widgets with true default", async () => {
    invokeMock.mockClear();
    await syncWidgets();
    await syncWidgets(false);

    expect(invokeMock).toHaveBeenNthCalledWith(1, "sync_widgets", { force: true });
    expect(invokeMock).toHaveBeenNthCalledWith(2, "sync_widgets", { force: false });
  });
});
