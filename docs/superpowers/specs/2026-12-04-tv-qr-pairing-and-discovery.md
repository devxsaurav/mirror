# TV QR Code Pairing, Deep Link & Multi-Layer LAN Discovery

## Goal & Why
When Android NSD (mDNS) fails on routers that block multicast or isolate mDNS traffic, pairing Mirror Mobile with Mirror TV should remain effortless and zero-typing. Users should be able to discover their TV automatically via a secondary LAN mechanism or connect in one scan using either Mirror Mobile's built-in QR scanner or the phone's stock camera app.

## Goals, Non-Goals, Anti-Goals
- **Goals:**
  - Zero-permission in-app QR scanning on Mobile via Google Play Services Code Scanner.
  - External phone camera deep-link support via an HTTP `/pair` bridge served directly by `TvCastServer` (`http://<tv-ip>:<port>/pair?...` -> `intent://pair?...#Intent;scheme=mirror;package=com.personal.mirror;end`) so stock cameras always treat it as a clickable link without needing an external domain.
  - 1-tap confirmation UI on Mobile before completing QR/deep-link pairing.
  - Automatic UDP LAN broadcast discovery (`:8788`) running alongside NSD.
  - On-demand fast `/24` Wi-Fi subnet scanner fallback alongside Manual IP entry.
  - Crisp, high-contrast QR codes on TV (`TvRemoteScreen` and `TvOtpDialog`) that keep the 10-foot layout balanced and unclipped.
- **Non-Goals:** Cloud relay / internet-routed casting across different networks, custom CameraX viewfinder UI, or adding `CAMERA` runtime permission to Mobile.
- **Anti-Goals:** Bloating the TV APK or RAM footprint, silently auto-pairing from an untrusted external intent without user confirmation, or breaking existing manual IP / NSD pairing.

## Constraints
- Mobile (`app`): use `com.google.android.gms:play-services-code-scanner` (no `CAMERA` permission); gracefully fall back to camera deep-link / manual IP if Play Services is unavailable.
- TV (`app-tv`): use `com.google.zxing:core` (R8-shrunk encoder only) with zero heavy UI dependencies.
- Pairing security: QR encodes the live rotating 4-digit PIN (which rotates immediately on successful pairing); Mobile always requires 1-tap user confirmation before calling `POST /v1/pair`.

## Chosen Approach
- **Unified HTTP QR URL + Intent Bridge:** TV encodes `http://<ip>:<port>/pair?pin=<PIN>&v=1&id=<id>&n=<name>&alt=<extraIps>`. In-app scanner parses it directly; external phone camera opens it on TV's local HTTP server, which immediately redirects to `mirror://pair?...` via Android Intent URI (with a manual "Open in Mirror" fallback button).
- *Alternatives ruled out:* Raw `mirror://pair` QR URLs are treated as plain text by many stock Android cameras; CameraX + bundled ZXing adds several MB and requires runtime camera permission.

## Spec
1. **`core-cast`:**
   - `CastPairingUri`: encodes/parses both `http://<ip>:<port>/pair?...` and `mirror://pair?...` into `CastPairingPayload(hosts, port, pin, deviceId, deviceName)`.
   - `TvCastServer`: adds public `GET /pair` HTML bridge page redirecting to `mirror://pair?...`.
   - `UdpLanDiscovery`: `TvUdpDiscoveryResponder` (reactive UDP `:8788` responder) + `MobileUdpScanner` (broadcast + directed-subnet broadcast prober).
   - `LanSubnetScanner`: bounded parallel TCP `:8787` + `/v1/info` scanner across the phone's local `/24` subnet with live progress reporting.
2. **`app-tv`:**
   - `TvQrCodeBox`: crisp ZXing-encoded QR Canvas with white quiet zone.
   - `TvRemoteScreen`: places QR code beside the 4-digit PIN tiles, above the stacked 1-2-3 connection instructions and `New PIN` / `Pause Receiver` controls.
   - `TvOtpDialog`: embeds a compact QR code in the "Fastest · Sync from Phone" strip.
   - `TvCastController`: starts/stops `TvUdpDiscoveryResponder` alongside `TvCastServer` and NSD.
3. **`app` (Mobile):**
   - `AndroidManifest.xml`: `singleTop` + `mirror://pair` intent-filter on `MainActivity`.
   - `MobileCastManager`: merges NSD + UDP + subnet-scan discoveries into `discoveredTvs`, exposes `subnetScanProgress`, `startSubnetScan()`, `stopSubnetScan()`, and multi-host `pairFromPayload(payload)`.
   - `CastComponents`: adds **Scan TV QR Code** button (Google Code Scanner), 1-tap **Confirm Pairing** card (for both in-app scan and deep link), and **Scan Wi-Fi Network** button with live progress bar.
