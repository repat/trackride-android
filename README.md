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

1. Server admin opens Drivers → driver → **Pair phone** and shows/scans the QR code, or sends
   the route QR by e-mail (manual token entry is supported in this skeleton; in-app QR
   scanning via ML Kit is planned).
2. Enter the server URL + pairing token in the app → the app exchanges it for a long-lived
   device token (`POST /api/v1/device/pair`) and stores it locally.
3. The route screen shows today's route with current/next stop, navigation handoff
   (geo intent), stop actions, and the tracking toggle.
4. Route-import QR tokens (from the server's e-mail flow) can be pasted into
   “Load route from QR token” for the same effect as scanning.

## Project layout

```
app/src/main/java/de/trackri/trackride/
├── MainActivity.kt     Pairing + route/stop UI (framework Views, big-button layout)
├── TrackRideApi.kt     Minimal HttpURLConnection client for API v1
├── LocationService.kt  Foreground service: platform location → POST /device/location (offline queue)
└── SessionStore.kt     Server/token persistence + offline queue storage
```

## Known limitations (before first field release)

- **Token storage is plain SharedPreferences** — migrate to EncryptedSharedPreferences /
  Keystore-backed storage before production use.
- **No in-app QR scanning yet** — manual token entry only (ML Kit/CameraX planned).
- **Release signing is not configured** (debug builds only); minification is off.
- Background-location behaviour on cheap devices (2 GB RAM, aggressive OEM battery savers)
  is **not yet validated on real hardware** — incl. the alternative of evaluating the
  Traccar Client SDK for location collection, whose licence/API/maintenance must be
  reviewed first.
- `usesCleartextTraffic=true` is set for local-development servers (`http://`);
  restrict cleartext to development builds before release.

## License

MIT — see [LICENSE](LICENSE).
