import { afterEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { EpisodeList } from "../EpisodeList.tsx";
import { HeroSpotlight } from "../HeroSpotlight.tsx";
import { OttBadge } from "../OttBadge.tsx";
import { OtpModalContent } from "../OtpModalContent.tsx";
import { PosterCard } from "../PosterCard.tsx";
import { Select } from "../Select.tsx";

afterEach(() => {
  cleanup();
});

describe("@mirror/ui components", () => {
  it("renders OttBadge in full and compact modes", () => {
    const { rerender } = render(<OttBadge ott="nf" />);
    expect(screen.getByText("Netflix")).toBeTruthy();

    rerender(<OttBadge ott="pv" compact />);
    expect(screen.getByText("PV")).toBeTruthy();
  });

  it("opens Select listbox and invokes onChange on option click", () => {
    const onChange = vi.fn();
    render(
      <Select
        ariaLabel="Quality"
        value="720p"
        onChange={onChange}
        options={[
          { value: "720p", label: "720p" },
          { value: "1080p", label: "1080p", hint: "HD" },
        ]}
      />,
    );

    const trigger = screen.getByRole("combobox", { name: "Quality" });
    expect(trigger.getAttribute("aria-activedescendant")).toBeNull();
    fireEvent.click(trigger);
    const activeId = trigger.getAttribute("aria-activedescendant");
    expect(activeId).toBeTruthy();
    expect(document.getElementById(activeId!)?.getAttribute("role")).toBe("option");
    fireEvent.click(screen.getByRole("option", { name: /1080p/i }));
    expect(onChange).toHaveBeenCalledWith("1080p");
  });

  it("triggers onSelect and onPrefetch on PosterCard interactions", () => {
    const onSelect = vi.fn();
    const onPrefetch = vi.fn();
    render(
      <PosterCard
        item={{ ott: "hs", id: "99", poster: "https://cdn.example/p.jpg" }}
        proxyBaseUrl="http://127.0.0.1:9000"
        onSelect={onSelect}
        onPrefetch={onPrefetch}
      />,
    );

    const btn = screen.getByRole("button", { name: "HS title" });
    fireEvent.mouseEnter(btn);
    expect(onPrefetch).toHaveBeenCalledWith("hs", "99");
    fireEvent.click(btn);
    expect(onSelect).toHaveBeenCalledWith("hs", "99");
  });

  it("renders HeroSpotlight logo alt and falls back to h1 when logo fails or is empty", () => {
    const { rerender } = render(
      <HeroSpotlight
        slides={[
          {
            id: "1",
            ott: "nf",
            img: "https://cdn.example/bg.jpg",
            logo: "https://cdn.example/logo.png",
            desc: "Sci-fi thriller",
            rating: "TV-MA",
            title: "Dark",
          },
        ]}
        proxyBaseUrl="http://127.0.0.1:9000"
        onOpenTitle={vi.fn()}
        onPlayNow={vi.fn(async () => {})}
      />,
    );

    const logo = screen.getByRole("img", { name: "Dark" });
    fireEvent.error(logo);
    expect(screen.getByRole("heading", { level: 1, name: "Dark" })).toBeTruthy();

    rerender(
      <HeroSpotlight
        slides={[
          {
            id: "2",
            ott: "pv",
            img: "https://cdn.example/bg2.jpg",
            logo: "",
            desc: "Drama",
            rating: "PG-13",
          },
        ]}
        proxyBaseUrl="http://127.0.0.1:9000"
        onOpenTitle={vi.fn()}
        onPlayNow={vi.fn(async () => {})}
      />,
    );
    expect(screen.getByRole("heading", { level: 1, name: "Featured title" })).toBeTruthy();
  });

  it("submits OtpModalContent only when code is entered", () => {
    const onSubmit = vi.fn((e: React.FormEvent) => e.preventDefault());
    const onCodeChange = vi.fn();
    render(
      <OtpModalContent
        imgUrl="https://cdn.example/otp.png"
        loadingImg={false}
        code="123456"
        submitting={false}
        error={null}
        onCodeChange={onCodeChange}
        onReloadImage={vi.fn()}
        onSubmit={onSubmit}
        onClose={vi.fn()}
      />,
    );

    const input = screen.getByLabelText(/type the 6 digits in the picture/i);
    fireEvent.change(input, { target: { value: "654321" } });
    expect(onCodeChange).toHaveBeenCalledWith("654321");

    fireEvent.click(screen.getByRole("button", { name: "Verify" }));
    expect(onSubmit).toHaveBeenCalledTimes(1);
  });

  it("renders EpisodeList seasons and episodes and fires play callback", () => {
    const onPlay = vi.fn();
    const onSelectSeason = vi.fn();
    render(
      <EpisodeList
        seasons={[
          { id: "s1", number: 1, label: "Season 1", episodes: 2 },
          { id: "s2", number: 2, label: "Season 2", episodes: 2 },
        ]}
        selectedSeasonId="s1"
        onSelectSeason={onSelectSeason}
        episodes={[
          {
            id: "ep1",
            num: 1,
            title: "Secrets",
            desc: "First episode",
            runtime: "52m",
            still: "",
          },
        ]}
        loadingSeason={false}
        nextPage={null}
        proxyBaseUrl="http://127.0.0.1:9000"
        fallbackBackdrop=""
        progressMap={{}}
        onPlayEpisode={onPlay}
      />,
    );

    expect(screen.getByText("Secrets")).toBeTruthy();
    fireEvent.click(screen.getByText("Secrets"));
    expect(onPlay).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByRole("button", { name: /Season 2/i }));
    expect(onSelectSeason).toHaveBeenCalledWith("s2");
  });

  it("uses resolved millisecond watch progress and completion status in EpisodeList", () => {
    render(
      <EpisodeList
        seasons={[{ id: "s1", number: 1, label: "Season 1", episodes: 1 }]}
        selectedSeasonId="s1"
        onSelectSeason={vi.fn()}
        episodes={[
          {
            id: "ep1",
            num: 1,
            title: "Finale",
            desc: "Last episode",
            runtime: "45m",
            still: "",
          },
        ]}
        loadingSeason={false}
        nextPage={null}
        proxyBaseUrl="http://127.0.0.1:9000"
        fallbackBackdrop=""
        progressMap={{
          ep1: {
            ott: "nf",
            contentId: "ep1",
            titleId: "show1",
            seasonId: "s1",
            title: "Show",
            epLabel: "S1 E1",
            epTitle: "Finale",
            poster: "",
            backdrop: "",
            positionSec: 0,
            durationSec: 0,
            positionMs: 2_600_000,
            durationMs: 2_700_000,
            completed: false,
            updatedAt: 1,
          },
        }}
        onPlayEpisode={vi.fn()}
      />,
    );

    expect(screen.getByText("Watched")).toBeTruthy();
  });
});
