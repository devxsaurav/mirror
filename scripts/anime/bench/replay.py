"""Deterministic what-if model only. No real decoder, TCP, ABR or CDN."""
# 4 Mbps fixed rendition. Every tick is 100 ms, with immediate access to bytes.
# Report the first 180s of media time under cyclic traces.
def replay(link, start, resume, cap, background):
    playing = False
    startup = None
    buffer = played = stalled = jobs = 0
    for tick in range(18000):
        capacity = link[(tick // 10) % len(link)]
        if background == "equal":
            jobs_rate = capacity / 2
        elif background == "priority":
            jobs_rate = 0 if buffer < 5 else (max(0, capacity-4) if buffer < 30 else capacity/2)
        else:
            jobs_rate = 0
        if buffer >= cap and background != "none":
            jobs_rate = capacity
        jobs += jobs_rate / 80
        buffer = min(cap, buffer + (capacity - jobs_rate) / 40)
        if not playing and buffer >= (start if startup is None else resume):
            playing = True
            if startup is None:
                startup = (tick + 1) / 10
        if playing and buffer >= 0.1:
            buffer -= 0.1
            played += 1
        else:
            playing = False
            if startup is not None:
                stalled += 1
        if played == 1800:
            return startup, stalled / 10, round(jobs, 2)
    raise ValueError("trace never finished")


print("trace,policy,startup_s,stall_s,background_MB")
for name, trace in [("stable", [10]), ("variable", [8]*6 + [1]*8 + [7]*8),
                    ("outage", [6]*5 + [0]*8 + [7]*16)]:
    for label, params in [("mobile", (1.5, 2.5, 90, "none")),
                          ("more-buffer", (3, 5, 120, "none")),
                          ("equal-share", (1.5, 2.5, 90, "equal")),
                          ("playback-priority", (1.5, 2.5, 90, "priority"))]:
        print(name, label, *replay(trace, *params), sep=",")
