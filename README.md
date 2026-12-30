# TrackRide Android

The driver app for [TrackRide](https://github.com/repat/trackride) — the lightweight,
privacy-preserving arrival tracking system for small businesses whose employees visit
customers during the day.

The driver pairs the phone once (QR pairing token from the dispatcher), works through the
stops of today's route (depart / arrive / complete / skip, with external navigation handoff),
and reports location **only while a route is active** via a foreground service. Location
uploads that fail offline are queued persistently and retried. No Google Play Services are
required — location comes from the platform `LocationManager` (GPS + network providers).

Server contract: [API v1](https://github.com/repat/trackride/blob/main/docs/api-v1.md)
(additive-only versioning; this app targets `/api/v1`).

## Building

Requires JDK 17+, Android SDK 36.

```bash
./gradlew assembleDebug   # APK in app/build/outputs/apk/debug/
./gradlew installDebug    # if a device/emulator is connected
```

## How pairing works (current skeleton)

1. Server admin opens Drivers → driver → **Pair phone**, or e-mails/downloads a route QR.
2. Tap **Scan pairing QR code** (camera permission on first use) and point the camera at the
   code — the app extracts server URL + token and pairs immediately
   (`POST /api/v1/device/pair`). Manual entry of server URL + token also works.
3. The route screen shows today's route with current/next stop, navigation handoff
   (geo intent), stop actions, and the tracking toggle.
4. **Scan route QR code** (or paste the token) loads a route via
   `POST /api/v1/device/route-import` — e.g. a QR e-mailed to the driver's private
   phone and scanned with the work phone.

## Project layout

```
app/src/main/java/de/trackri/trackride/
├── MainActivity.kt     Pairing + route/stop UI (framework Views, big-button layout)
├── QrScannerActivity.kt  CameraX + ML Kit QR scanning (bundled model, no Play Services)
├── TrackRideApi.kt     Minimal HttpURLConnection client for API v1
├── LocationService.kt  Foreground service: filtering, backoff retry, fast first fix
├── LocationQueue.kt    SQLite FIFO offline queue (survives restarts, capped)
├── BootReceiver.kt     Restarts tracking after reboot/update when it was on
└── SessionStore.kt     Server/token persistence, tracking toggle, diagnostics log
```

## Background-tracking design

The reliability *concepts* here are adapted from the
[Traccar Client SDK](https://github.com/traccar/traccar-client-sdk) (Apache-2.0) —
implemented ourselves on platform APIs, keeping TrackRide's own JSON API instead of
Traccar's OsmAnd protocol:

- SQLite-backed FIFO offline queue (oldest-first, deleted only after server acceptance,
  capped at 2,000 points)
- Upload retry with exponential backoff (5 s → 5 min) plus a connectivity callback that
  flushes the queue immediately when the network returns
- Acceptance filter: upload on ≥15 m movement, ≥60 s heartbeat, or ≥30° heading change
  while moving (stationary phones don't burn battery or spam the server)
- Fast first fix at service start, `START_REDELIVER_INTENT`, boot/update restart when
  tracking was left on, and an in-app diagnostics log for field support

## Known limitations (before first field release)

- **Token storage is plain SharedPreferences** — migrate to EncryptedSharedPreferences /
  Keystore-backed storage before production use.
- **Release signing is not configured** (debug builds only); minification is off.
- Background-location behaviour on cheap devices (2 GB RAM, aggressive OEM battery savers)
  is **not yet validated on real hardware**. Deliberate decision: implement the Traccar
  Client SDK's reliability concepts ourselves (see above) rather than depend on the SDK
  library — revisit if field testing shows OEM killers defeating the foreground service.
- `usesCleartextTraffic=true` is set for local-development servers (`http://`);
  restrict cleartext to development builds before release.

## License

MIT — see [LICENSE](LICENSE).
