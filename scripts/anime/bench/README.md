# Mirror anime performance experiments

These are opt-in experiments. No production defaults change. Run from the repository root with the project's Rust dependencies cached, Python 3, FFmpeg with libx264, and JDK 17. The Rust and media experiments bind only to loopback. No live accounts or provider URLs are required.

```sh
export RUSTUP_TOOLCHAIN=stable
python3 scripts/anime/bench/transfer.py > /tmp/mirror-transfer.log
python3 scripts/anime/bench/media.py > /tmp/mirror-media.log
python3 scripts/anime/bench/report.py /tmp/mirror-media.log /tmp/mirror-transfer.log
java scripts/anime/bench/SegmentBuffers.java > scripts/anime/bench/buffers.csv
python3 scripts/anime/bench/replay.py > scripts/anime/bench/replay.csv
cargo test --offline -p mirror-core --lib downloader::tests_transfer::bench -- --ignored --nocapture
(cd android-app && MIRROR_BENCH=1 ./gradlew :core-data:testDebugUnitTest --tests '*AnimeResolveBenchmark' --rerun)
```

## Reading the results

The checked-in samples.csv and confirmation.csv are pre-integration experiments, not release performance claims. The first two scripts discard one warm-up pair, then alternate the order across seven pairs. The report writes samples.csv with integer microseconds. Each comparison uses the two arm medians. Time saved is 1 − candidate / baseline. Speedup is baseline / candidate. Don't add gains across scenarios. Run on an idle machine to reduce noise. The checked-in measurements were taken on a shared development host, with some builds and other benchmarks running concurrently.

### Rust transfers

The driver copies mirror-core into a temporary directory and injects isolated test variants there. The chapter overlap arm now runs the production transfer schedule. The fixed MP4 limits override the adaptive pacer, and the probe arm is an experiment only. Production uses passive delivery observations rather than racing sample downloads. It deliberately depends on current function names and source structure. Run only the indicated benchmark tests in this copy. Success paths are compared, without attempting to implement production cancellation, error handling or a complete adaptive controller. The fixture uses the real Rust transfer code with artificial bytes, not playable episodes. It validates the MP4 byte sequence, HLS segments or extracted intro/outro as applicable. The queue polls completion at about 20 ms intervals.

- **mp4-cap4 / mp4-cap8** compare four and eight concurrent 8 MiB ranges on a 64 MiB file. Server slots constrain the 80 ms delay before forming a response, not socket throughput. These aren't real CDN rate limits.
- **chapters** compares sequential and overlapped chapter retrieval against a 250 ms media response and 180 ms chapter response. The time saved is an absolute delay, not a percentage applicable to a full episode.
- **slow-first / fast-first** compare automatic selection with racing one segment from each equal-quality candidate and pinning the first complete response. Includes lookup, probing, provider pinning, and a 48 × 64 KiB transfer. Sampled bytes are not reused. Both paths collect offers before enqueue. The first playlist arrives sooner. Segment delays are 120 vs 35 ms, then reversed. No historical scoring is implemented.

### FFmpeg and storage

The fixture is 16 seconds of generated 720p24 video, split into eight 2-second HLS segments. The loopback server adds 60 ms plus payload size / 5 MiB/s per uncached request. A warm hit uses the same HTTP path without that delay. Byte identity is verified by SHA-256. Prefetch work is outside the timed interval and still costs bandwidth. This is an experimental cache model, not a Media3, HLS.js or disk-cache measurement.

- **manifest** warms only the playlist. **preload** also warms the first two segments. Each times a new FFmpeg process through receipt of a raw frame and process exit, including decoder setup.
- **seek** opens at 8 seconds with a cold vs fully warm asset set. It is not an in-player scrub.
- **reuse-four-of-eight** fetches sequentially with zero vs four warm segments. It does not use Mirror's parallel downloader.
- **publish** remuxes locally, comparing a staging copy with direct output. Both include reading the final file. No Android MediaStore or durability flush is involved.

### Allocation and replay

SegmentBuffers compares whole-body vs 64 KiB streaming Java cipher calls on the same generated 4 MiB segment, verifying equal output digests. It measures current-thread heap allocations inside the processing loop, excluding initialization. It does not measure Android RSS, peak memory or network overhead.

Replay is an illustrative buffer model on synthetic bandwidth traces, with fixed 4 Mbps media and 100 ms ticks. Equal sharing is a hypothetical baseline. It cannot establish changes in real rebuffering, bitrate adaptation or battery usage.

## Optional live check

`cargo test -p mirror-core --lib anime::tests::live_anime_manifest_timings -- --ignored --nocapture` contacts the configured providers and reads the selected HLS playlist six times. It expects an HLS winner. The recorded run is in live-manifest.txt. The first request uses a fresh client. The next five use the same client and URL. The cold and repeat resolver measurements are one pair with the existing URL cache. This is an observational baseline, not an A/B test or a measurement of rendered video.


## Integration checks

The default Rust suite includes a loopback test covering resolution, two proxy segment reads and
a completed offline transfer. It requires one upstream master and one upstream segment fetch,
checks the saved bytes, and separately verifies that authorization failures refresh the master.
The Android tests exercise overlapping resolves, request identity, signed expiry, bounded AES
processing, player pressure, and cancellation. The actual Media3 cache and player still need
device checks with representative signed HLS and MP4 sources.

```sh
cargo test --offline -p mirror-core --lib
cargo check --offline -p net-mirror-rust --lib
(cd desktop && pnpm exec tsc --noEmit && pnpm exec vitest run)
(cd android-app && ./gradlew :core-player:testDebugUnitTest :core-data:testDebugUnitTest :app:testDebugUnitTest :app-tv:testDebugUnitTest)
```
