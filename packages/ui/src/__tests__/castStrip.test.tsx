import { afterEach, describe, expect, it, vi } from "vitest";
import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import {
  CastStrip,
  getCastInitials,
  normalizeTitleCast,
  useTitleCast,
  type TitleCastLookupTarget,
  type TitleCastMember,
} from "../CastStrip.tsx";

afterEach(() => {
  cleanup();
  localStorage.clear();
  vi.restoreAllMocks();
});

const SAMPLE_CAST: TitleCastMember[] = [
  {
    name: "Bryan Cranston",
    photo: "https://cdn.example/bryan.jpg",
    character: "Walter White",
  },
  {
    name: "Aaron Paul",
    photo: null,
    character: "Jesse Pinkman",
  },
  {
    name: "Anna Gunn",
    photo: "https://cdn.example/anna.jpg",
    character: null,
  },
];

describe("CastStrip helpers", () => {
  it("computes initials safely for single, multi-word, padded, Unicode, and empty names", () => {
    expect(getCastInitials("Bryan Cranston")).toBe("BC");
    expect(getCastInitials("Zendaya")).toBe("Z");
    expect(getCastInitials("  anna   de   armas  ")).toBe("AA");
    expect(getCastInitials("Élodie Yung")).toBe("ÉY");
    expect(getCastInitials("   ")).toBe("?");
  });

  it("normalizes cast entries by trimming strings and dropping empty names", () => {
    expect(
      normalizeTitleCast([
        { name: "  Bryan Cranston ", photo: " https://img/1.jpg ", character: "  " },
        { name: "   ", photo: "https://img/skip.jpg", character: "Ghost" },
        { name: "Aaron Paul", photo: "", character: " Jesse " },
      ]),
    ).toEqual([
      { name: "Bryan Cranston", photo: "https://img/1.jpg", character: null },
      { name: "Aaron Paul", photo: null, character: "Jesse" },
    ]);
  });
});

describe("CastStrip component", () => {
  it("renders nothing when cast is empty or contains only blank names", () => {
    const { container, rerender } = render(
      <CastStrip cast={[]} proxyBaseUrl="http://127.0.0.1:9000" />,
    );
    expect(container.firstChild).toBeNull();

    rerender(
      <CastStrip
        cast={[{ name: "   ", photo: null, character: null }]}
        proxyBaseUrl="http://127.0.0.1:9000"
      />,
    );
    expect(container.firstChild).toBeNull();
  });

  it("renders names, optional characters, initials fallback, and no links", () => {
    const { container } = render(
      <CastStrip cast={SAMPLE_CAST} proxyBaseUrl="http://127.0.0.1:9000" />,
    );

    expect(screen.getByRole("heading", { level: 2, name: "Cast" })).toBeTruthy();
    expect(screen.getByText("Bryan Cranston")).toBeTruthy();
    expect(screen.getByText("Walter White")).toBeTruthy();
    expect(screen.getByText("Aaron Paul")).toBeTruthy();
    expect(screen.getByText("Jesse Pinkman")).toBeTruthy();
    expect(screen.getByText("Anna Gunn")).toBeTruthy();
    expect(screen.getByText("AP")).toBeTruthy();
    expect(container.querySelectorAll("a").length).toBe(0);

  });

  it("falls back to initials when a portrait image fails to load", () => {
    const { container } = render(
      <CastStrip
        cast={[
          {
            name: "Giancarlo Esposito",
            photo: "https://cdn.example/broken.jpg",
            character: "Gus Fring",
          },
        ]}
        proxyBaseUrl="http://127.0.0.1:9000"
      />,
    );

    const img = container.querySelector("img");
    expect(img).toBeTruthy();
    fireEvent.error(img!);

    expect(screen.getByText("GE")).toBeTruthy();
    expect(container.querySelector("img")).toBeNull();
  });

  it("remembers the arrow setting across titles and remounts", () => {
    const first = render(<CastStrip cast={SAMPLE_CAST} proxyBaseUrl="" />);
    fireEvent.click(screen.getByRole("button", { name: "Collapse cast" }));
    expect(first.container.textContent).toBe("Cast");
    first.unmount();
    render(<CastStrip cast={SAMPLE_CAST.slice(1)} proxyBaseUrl="" />);
    expect(screen.queryByText("Aaron Paul")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Expand cast" }));
    expect(screen.getByText("Aaron Paul")).toBeTruthy();
  });

  it("scrolls horizontally when desktop scroll controls are clicked", () => {
    render(<CastStrip cast={SAMPLE_CAST} proxyBaseUrl="http://127.0.0.1:9000" />);

    const leftBtn = screen.getByRole("button", { name: "Scroll cast left" });
    const rightBtn = screen.getByRole("button", { name: "Scroll cast right" });
    const scroller = leftBtn.closest("section")!.querySelector(".overflow-x-auto") as HTMLDivElement;

    const scrollByMock = vi.fn();
    Object.defineProperty(scroller, "scrollBy", { value: scrollByMock, configurable: true });
    Object.defineProperty(scroller, "clientWidth", { value: 400, configurable: true });
    Object.defineProperty(scroller, "scrollWidth", { value: 1200, configurable: true });
    Object.defineProperty(scroller, "scrollLeft", { value: 100, configurable: true });

    fireEvent.scroll(scroller);

    expect((leftBtn as HTMLButtonElement).disabled).toBe(false);
    expect((rightBtn as HTMLButtonElement).disabled).toBe(false);

    fireEvent.click(rightBtn);
    expect(scrollByMock).toHaveBeenCalledWith({ left: 320, behavior: "smooth" });

    fireEvent.click(leftBtn);
    expect(scrollByMock).toHaveBeenCalledWith({ left: -320, behavior: "smooth" });
  });
});

describe("useTitleCast hook", () => {
  function HookHarness({
    detail,
    fetcher,
  }: {
    detail: TitleCastLookupTarget | null;
    fetcher: (title: string, year: string, kind: string) => Promise<TitleCastMember[]>;
  }) {
    const cast = useTitleCast(detail, fetcher);
    return (
      <ul>
        {cast.map((m, idx) => (
          <li key={`${m.name}:${idx}`}>{m.name}</li>
        ))}
      </ul>
    );
  }

  it("fetches cast for title/year/kind and ignores stale responses on title switch", async () => {
    let resolveFirst!: (val: TitleCastMember[]) => void;
    let resolveSecond!: (val: TitleCastMember[]) => void;

    const fetcher = vi.fn((title: string) => {
      if (title === "First") {
        return new Promise<TitleCastMember[]>((resolve) => {
          resolveFirst = resolve;
        });
      }
      return new Promise<TitleCastMember[]>((resolve) => {
        resolveSecond = resolve;
      });
    });

    const firstDetail: TitleCastLookupTarget = {
      id: "1",
      ott: "nf",
      type: "movie",
      title: "First",
      year: "2020",
    };
    const secondDetail: TitleCastLookupTarget = {
      id: "2",
      ott: "pv",
      type: "series",
      title: "Second",
      year: "2024",
    };

    const { rerender } = render(<HookHarness detail={firstDetail} fetcher={fetcher} />);
    expect(fetcher).toHaveBeenCalledWith("First", "2020", "movie");

    rerender(<HookHarness detail={secondDetail} fetcher={fetcher} />);
    expect(fetcher).toHaveBeenCalledWith("Second", "2024", "series");

    await act(async () => {
      resolveSecond([{ name: "New Lead", photo: null, character: "Hero" }]);
    });
    await waitFor(() => {
      expect(screen.getByText("New Lead")).toBeTruthy();
    });

    await act(async () => {
      resolveFirst([{ name: "Stale Lead", photo: null, character: "Old" }]);
    });
    expect(screen.queryByText("Stale Lead")).toBeNull();
    expect(screen.getByText("New Lead")).toBeTruthy();
  });

  it("handles failed cast fetches gracefully without throwing", async () => {
    const fetcher = vi.fn(async () => {
      throw new Error("network down");
    });

    render(
      <HookHarness
        detail={{
          id: "3",
          ott: "hs",
          type: "series",
          title: "Broken Show",
          year: "2021",
        }}
        fetcher={fetcher}
      />,
    );

    await waitFor(() => {
      expect(fetcher).toHaveBeenCalledWith("Broken Show", "2021", "series");
    });
    expect(screen.queryAllByRole("listitem").length).toBe(0);
  });
});
